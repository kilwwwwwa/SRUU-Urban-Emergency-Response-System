package projet;

import static projet.EmergencyOntology.*;

import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.TickerBehaviour;
import jade.lang.acl.ACLMessage;
import java.io.FileWriter;
import java.io.IOException;
import java.io.PrintWriter;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Agent Enregistreur (service DF : LOGGER). Agent PASSIF : il ne fait que recevoir des INFORM
 * (EVENT|idIncident|details) et n'envoie jamais de message qui modifierait l'état du système.
 *
 * Fichiers produits (dans le répertoire de lancement) :
 *  - sruu_log.txt     : journal structuré  horodatage ; événement ; incident ; émetteur ; détails
 *  - sruu_rapport.txt : rapport de métriques, mis à jour toutes les 10 s et à l'arrêt
 */
public class LoggerAgent extends Agent {

    private static final String NOM_FICHIER_JOURNAL = "sruu_log.txt";
    private static final String NOM_FICHIER_BILAN = "sruu_rapport.txt";
    private static final long INTERVALLE_BILAN_MS = 10000;
    private static final DateTimeFormatter FORMAT_HEURE = DateTimeFormatter.ofPattern("HH:mm:ss.SSS");

    private static class Stats {
        final String id;
        String categorie = "?";
        String niveauGravite = "?";
        long heureCreation;
        Long heurePremiereArrivee = null;
        Long tempsResolution = null;
        boolean nbEchecs = false;
        int nbAbandons = 0;
        int nbReaffectations = 0;
        int nbAffectations = 0;

        Stats(String id, long heureCreation) {
            this.id = id;
            this.heureCreation = heureCreation;
        }

        String situation() {
            if (tempsResolution != null) {
                return "RESOLU";
            }
            return nbEchecs ? "NON_RESOLU" : "EN_COURS";
        }
    }

    private final Map<String, Stats> statistiques = new LinkedHashMap<>();
    private final long heureDebut = System.currentTimeMillis();
    private PrintWriter journaliser;
    private int nombreEvenements = 0;
    private int nombreSaturations = 0;
    private int nombrePassages = 0;

    @Override
    protected void setup() {
        inscrireService(this, SERVICE_JOURNAL);
        try {
            journaliser = new PrintWriter(new FileWriter(NOM_FICHIER_JOURNAL, false), true);
            journaliser.println("# Journal des incidents");
            journaliser.println("# horodatage ; evenement ; incident ; emetteur ; details");
        } catch (IOException e) {
            System.err.printf("[%s] Impossible d'ouvrir %s : %s%n", getLocalName(), NOM_FICHIER_JOURNAL, e.getMessage());
        }
        noter("LOGGER_START", "-", getLocalName(), "Enregistreur initialisé en mode passif");
        System.out.printf("[%s] Enregistreur actif (journal -> %s, rapport -> %s)%n",
            getLocalName(), NOM_FICHIER_JOURNAL, NOM_FICHIER_BILAN);

        addBehaviour(new CyclicBehaviour(this) {
            @Override
            public void action() {
                ACLMessage message_recu = receive();
                if (message_recu == null) {
                    block();
                    return;
                }
                if (message_recu.getPerformative() == ACLMessage.INFORM) {
                    try {
                        memoriser(message_recu);
                    } catch (RuntimeException e) {
                        noter("LOG_ERROR", "-", message_recu.getSender().getLocalName(), String.valueOf(message_recu.getContent()));
                    }
                }
            }
        });

        // Rapport intermédiaire périodique (utile si la plateforme est tuée brutalement)
        addBehaviour(new TickerBehaviour(this, INTERVALLE_BILAN_MS) {
            @Override
            protected void onTick() {
                sauvegarderBilan(false);
            }
        });
    }

    private void memoriser(ACLMessage message_recu) {
        String[] morceaux = decouper(message_recu.getContent());
        if (morceaux.length < 2) {
            return;
        }
        String evt = morceaux[0];
        String numIncident = morceaux[1];
        String infos = morceaux.length >= 3 ? morceaux[2] : "";
        long now = System.currentTimeMillis();
        nombreEvenements++;
        noter(evt, numIncident, message_recu.getSender().getLocalName(), infos);

        if ("HOSPITAL_SATURATION".equals(evt)) {
            nombreSaturations++;
        }
        if ("CORRIDOR_OPEN".equals(evt)) {
            nombrePassages++;
        }
        if (numIncident == null || numIncident.isEmpty() || "-".equals(numIncident) || "UNKNOWN".equals(numIncident)) {
            return;
        }

        Stats chaine = statistiques.computeIfAbsent(numIncident, clefCourante -> new Stats(clefCourante, now));
        switch (evt) {
            case "NEW_INCIDENT":
                chaine.heureCreation = now;
                chaine.categorie = donnee(infos, "type", "?");
                chaine.niveauGravite = donnee(infos, "sev", "?");
                break;
            case "ASSIGNED":
                chaine.nbAffectations++;
                break;
            case "REASSIGNED":
                chaine.nbAffectations++;
                chaine.nbReaffectations++;
                break;
            case "ARRIVED":
                if (chaine.heurePremiereArrivee == null) {
                    chaine.heurePremiereArrivee = now;
                }
                break;
            case "ABORT":
                chaine.nbAbandons++;
                break;
            case "INCIDENT_RESOLVED":
                chaine.tempsResolution = now;
                break;
            case "INCIDENT_UNRESOLVED":
                chaine.nbEchecs = true;
                break;
            default:
                break;
        }
    }

    private static String donnee(String infos, String clef, String valeurParDefaut) {
        for (String champs : infos.split(" ")) {
            if (champs.startsWith(clef + "=")) {
                return champs.substring(clef.length() + 1);
            }
        }
        return valeurParDefaut;
    }

    private void noter(String nomEvenement, String incident, String expediteur, String infos) {
        if (journaliser != null) {
            journaliser.printf("%s ; %-20s ; %-12s ; %-12s ; %s%n",
                LocalDateTime.now().format(FORMAT_HEURE), nomEvenement, incident, expediteur, infos);
        }
    }

    //Rapport

    private String preparerBilan(boolean heureFin) {
        int somme = statistiques.size();
        int nbResolus = 0;
        int nonTraites = 0;
        int enTraitement = 0;
        int nbAbandons = 0;
        int nbReaffectations = 0;
        long totalTempsReponse = 0;
        int totalReponses = 0;
        long reponseMin = Long.MAX_VALUE;
        long reponseMax = 0;
        long totalTempsResolution = 0;
        Map<String, int[]> comptageParType = new LinkedHashMap<>(); // type -> {total, résolus}

        for (Stats chaine : statistiques.values()) {
            nbAbandons += chaine.nbAbandons;
            nbReaffectations += chaine.nbReaffectations;
            int[] t = comptageParType.computeIfAbsent(chaine.categorie, clefCourante -> new int[2]);
            t[0]++;
            if (chaine.heurePremiereArrivee != null) {
                long fonctionCherchee = chaine.heurePremiereArrivee - chaine.heureCreation;
                totalTempsReponse += fonctionCherchee;
                totalReponses++;
                reponseMin = Math.min(reponseMin, fonctionCherchee);
                reponseMax = Math.max(reponseMax, fonctionCherchee);
            }
            if (chaine.tempsResolution != null) {
                nbResolus++;
                t[1]++;
                totalTempsResolution += chaine.tempsResolution - chaine.heureCreation;
            } else if (chaine.nbEchecs) {
                nonTraites++;
            } else {
                enTraitement++;
            }
        }

        StringBuilder texteBilan = new StringBuilder();
        texteBilan.append(heureFin ? " RAPPORT FINAL SRUU\n" : " RAPPORT INTERMEDIAIRE SRUU\n");
        texteBilan.append(String.format("Genere a              : %s%n", LocalDateTime.now().format(FORMAT_HEURE)));
        texteBilan.append(String.format("Duree de simulation   : %s s%n", formater((System.currentTimeMillis() - heureDebut) / 1000.0)));
        texteBilan.append(String.format("Évenements journalises: %d%n%n", nombreEvenements));
        texteBilan.append(String.format("Incidents total       : %d%n", somme));
        texteBilan.append(String.format("  résolus             : %d%n", nbResolus));
        texteBilan.append(String.format("  non résolus         : %d%n", nonTraites));
        texteBilan.append(String.format("  en cours            : %d%n%n", enTraitement));
        texteBilan.append(String.format("Temps de réponse moyen (alerte -> 1re unité sur place) : %s s%n",
            totalReponses > 0 ? formater(totalTempsReponse / (double) totalReponses / 1000.0) : "n/a"));
        if (totalReponses > 0) {
            texteBilan.append(String.format("  min / max          : %s s / %s s%n",
                formater(reponseMin / 1000.0), formater(reponseMax / 1000.0)));
        }
        texteBilan.append(String.format("Temps de résolution moyen (alerte -> incident clos)    : %s s%n%n",
            nbResolus > 0 ? formater(totalTempsResolution / (double) nbResolus / 1000.0) : "n/a"));
        texteBilan.append(String.format("Abandons (ABORT)      : %d%n", nbAbandons));
        texteBilan.append(String.format("Réaffectations        : %d%n", nbReaffectations));
        texteBilan.append(String.format("Corridors ouverts     : %d%n", nombrePassages));
        texteBilan.append(String.format("Alertes saturation    : %d%n%n", nombreSaturations));

        texteBilan.append("Par type :\n");
        for (Map.Entry<String, int[]> e : comptageParType.entrySet()) {
            texteBilan.append(String.format("  %-20s %d incident(s), %d résolu(s)%n", e.getKey(), e.getValue()[0], e.getValue()[1]));
        }

        texteBilan.append("\nDétail :\n");
        texteBilan.append(String.format("  %-12s %-20s %-4s %-10s %-10s %-10s %-4s %-4s%n",
            "incident", "type", "grav", "etat", "reponse_s", "resol_s", "abd", "reaf"));
        for (Stats chaine : statistiques.values()) {
            texteBilan.append(String.format("  %-12s %-20s %-4s %-10s %-10s %-10s %-4d %-4d%n",
                chaine.id, chaine.categorie, chaine.niveauGravite, chaine.situation(),
                chaine.heurePremiereArrivee != null ? formater((chaine.heurePremiereArrivee - chaine.heureCreation) / 1000.0) : "-",
                chaine.tempsResolution != null ? formater((chaine.tempsResolution - chaine.heureCreation) / 1000.0) : "-",
                chaine.nbAbandons, chaine.nbReaffectations));
        }

        texteBilan.append("\nIncidents non résolus / en cours : ");
        StringBuilder listeTemp = new StringBuilder();
        for (Stats chaine : statistiques.values()) {
            if (chaine.tempsResolution == null) {
                listeTemp.append(chaine.id).append('(').append(chaine.situation()).append(") ");
            }
        }
        texteBilan.append(listeTemp.length() == 0 ? "aucun" : listeTemp.toString().trim()).append('\n');
        return texteBilan.toString();
    }

    private void sauvegarderBilan(boolean heureFin) {
        String bilan = preparerBilan(heureFin);
        try (PrintWriter w = new PrintWriter(new FileWriter(NOM_FICHIER_BILAN, false))) {
            w.print(bilan);
        } catch (IOException e) {
            System.err.printf("[%s] Ecriture du rapport impossible : %s%n", getLocalName(), e.getMessage());
        }
        if (heureFin) {
            if (journaliser != null) {
                journaliser.println();
                journaliser.print(bilan);
            }
            System.out.println(bilan);
        }
    }

    @Override
    protected void takeDown() {
        sauvegarderBilan(true);
        if (journaliser != null) {
            journaliser.close();
        }
        retirerService(this);
    }
}
