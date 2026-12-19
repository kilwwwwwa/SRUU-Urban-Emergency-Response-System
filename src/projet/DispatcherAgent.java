package projet;

import static projet.EmergencyOntology.*;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.WakerBehaviour;
import jade.domain.FIPANames;
import jade.lang.acl.ACLMessage;
import java.util.ArrayList;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 Agent Répartiteur :
 
  Un incident est découpé en MISSIONS (une par rôle nécessaire) :
    FIRE                -> FIRE (pompiers) + PERIMETER (police)
   MEDICAL             -> MEDICAL (ambulance)
    EFFONDREMENT -> RESCUE (pompiers) + PERIMETER (police) + MEDICAL (ambulance)
 
  Chaque mission est attribuée par un FIPA Contract Net :
    CFP -> PROPOSE / REFUSE -> ACCEPT_PROPOSAL (gagnant) + REJECT_PROPOSAL (autres) -> REQUEST ALLER_VERS
 
  Fonction d'utilité (toutes les variables sont normalisées dans [0,1]) :
 
     U = POIDS_COMPATIBILITE·m  −  POIDS_DISTANCE·(d / D)  −  POIDS_TEMPS·(1 + POIDS_GRAVITE·(g−1)/4)·min(eta/TEMPS_MAX, 1)  −  POIDS_CHARGE·w
  
     m   : correspondance type d'unité / rôle (score unité / 10)
     d   : distance euclidienne unité -> incident (calculée à partir des coordonnées reçues par ACL)
    D   : diagonale de la grille 100x100 (≈141)
    eta : temps d'arrivée estimé (en ticks) annoncé par l'unité
    g   : gravité de l'incident (1..5) : plus elle est élevée, plus le temps d'arrivée pèse
    w   : charge de travail récente de l'unité (fraction du temps occupée sur ~20 s)

 Robustesse :
 chaque tour de CFP a une étiquette (reply-with) : les réponses en retard sont rejetées
 délai CFP (WakerBehaviour) : on n'attend jamais indéfiniment une réponse
 aucune offre -> mission en file d'attente, relance périodique + relance immédiate
 dès qu'une unité annonce AVAILABLE ; abandon définitif après NB_ESSAIS_MAX
 ABORT (pompiers sans eau) ou FAILURE (unité déjà prise) -> réaffectation automatique
 */
public class DispatcherAgent extends Agent {

    // ---------- Pondérations de la fonction d'utilité ----------
    static final double POIDS_COMPATIBILITE = 10.0;
    static final double POIDS_DISTANCE = 3.0;
    static final double POIDS_TEMPS = 4.0;
    static final double POIDS_GRAVITE = 1.0;
    static final double POIDS_CHARGE = 2.0;
    static final double DIST_MAXIMALE = Math.hypot(100, 100);
    static final double TEMPS_MAX = 30.0; // ticks
    // Seuil d'acceptabilité : une offre d'utilité < SCORE_MINIMUM est refusée (on attend une meilleure unité),
    // sauf après LIMITE_ESSAIS tentatives (on accepte alors la meilleure offre disponible).
    static final double SCORE_MINIMUM = 1.0;
    static final int LIMITE_ESSAIS = 3;

    // ---------- Délais ----------
    static final long DELAI_APPEL_MS = 1500;
    static final long DELAI_RELANCE_MS = 5000;
    static final long DELAI_RELANCE_RESERVE_MS = 500;
    static final int NB_ESSAIS_MAX = 12;

    private static class Incident {
        final String id;
        final String categorie;
        final int niveauGravite;
        final double x;
        final double y;
        final long heureCreation = System.currentTimeMillis();
        final Map<String, Mission> listeMissions = new LinkedHashMap<>();
        boolean zoneSecurisee = false;
        boolean termine = false;

        Incident(String id, String categorie, int niveauGravite, double x, double y) {
            this.id = id;
            this.categorie = categorie;
            this.niveauGravite = niveauGravite;
            this.x = x;
            this.y = y;
        }
    }

    private static class Mission {
        final String id;
        final String fonction;
        final Incident sinistre;
        String situation = "NEW"; // NEW, CFP, WAITING_UNIT, ASSIGNED, ON_SCENE, DONE, FAILED
        AID vehicule = null;
        int numeroTour = 0;
        String etiquetteTour = "";
        int nombreContactes = 0;
        int nombreRetours = 0;
        boolean choixFait = false;
        boolean refusOccupe = false; // une unité libre a refusé car déjà en négociation ailleurs
        int nbEssais = 0;
        boolean dejaDonnee = false; // vrai si une unité a déjà eu cette mission
        int resteAFaire = -1; // -1 = durée par défaut de l'unité
        final List<Offre> listeOffres = new ArrayList<>();

        Mission(String id, String fonction, Incident sinistre) {
            this.id = id;
            this.fonction = fonction;
            this.sinistre = sinistre;
        }

        boolean estFinie() {
            return "DONE".equals(situation) || "FAILED".equals(situation);
        }
    }

    private static class Offre {
        final ACLMessage message_recu;
        final AID vehicule;
        final double longueur;
        final double tempsArrivee;
        final double occupation;
        final double compatibilite;
        final double score;

        Offre(ACLMessage message_recu, AID vehicule, double longueur, double tempsArrivee, double occupation, double compatibilite, double score) {
            this.message_recu = message_recu;
            this.vehicule = vehicule;
            this.longueur = longueur;
            this.tempsArrivee = tempsArrivee;
            this.occupation = occupation;
            this.compatibilite = compatibilite;
            this.score = score;
        }
    }

    private final Map<String, Incident> listeIncidents = new LinkedHashMap<>();
    private final Map<String, Mission> listeMissions = new LinkedHashMap<>();

    @Override
    protected void setup() {
        inscrireService(this, SERVICE_REPARTITION);
        System.out.printf("[%s] Dispatcher pret et enregistre sur le DF.%n", getLocalName());

        addBehaviour(new CyclicBehaviour(this) {
            @Override
            public void action() {
                ACLMessage message_recu = receive();
                if (message_recu == null) {
                    block();
                    return;
                }
                try {
                    switch (message_recu.getPerformative()) {
                        case ACLMessage.INFORM:
                            gererInformation(message_recu);
                            break;
                        case ACLMessage.PROPOSE:
                            gererProposition(message_recu);
                            break;
                        case ACLMessage.REFUSE:
                            gererRefus(message_recu);
                            break;
                        case ACLMessage.FAILURE:
                            gererEchec(message_recu);
                            break;
                        default:
                            break;
                    }
                } catch (RuntimeException e) {
                    // Un message mal formé ne doit jamais tuer le répartiteur
                    System.err.printf("[%s] Message ignoree (%s) : %s%n",
                        getLocalName(), e, message_recu.getContent());
                }
            }
        });
    }


    //INFORM : alertes capteurs, statuts des unités, saturation hospitalière

    private void gererInformation(ACLMessage message_recu) {
        String[] morceaux = decouper(message_recu.getContent());
        if (morceaux.length == 0) {
            return;
        }
        switch (morceaux[0]) {
            case ALERTE:
                ajouterIncident(morceaux);
                break;
            case ETAT_UNITE:
                actualiserEtat(message_recu, morceaux);
                break;
            case HOPITAL_PLEIN:
                String sinistre = morceaux.length > 1 ? trouverIncident(morceaux[1]) : "GLOBAL";
                System.out.printf("[%s] ALERTE CRITIQUE : saturation hospitalière (%s)%n", getLocalName(), sinistre);
                journaliser(this, "HOSPITAL_SATURATION", sinistre, "source=" + message_recu.getSender().getLocalName());
                break;
            default:
                break;
        }
    }

    private void ajouterIncident(String[] morceaux) {
        // ALERT|idIncident|type|gravite|x|y
        if (morceaux.length < 6 || listeIncidents.containsKey(morceaux[1])) {
            return;
        }
        Incident sinistre = new Incident(morceaux[1], morceaux[2], enEntier(morceaux[3]), enReel(morceaux[4]), enReel(morceaux[5]));
        listeIncidents.put(sinistre.id, sinistre);

        for (String fonction : fonctionsRequises(sinistre.categorie)) {
            Mission mis = new Mission(idMission(sinistre.id, fonction), fonction, sinistre);
            sinistre.listeMissions.put(mis.id, mis);
            listeMissions.put(mis.id, mis);
        }

        System.out.printf("[%s] Nouvel incident %s : %s gravité %d en (%s, %s) -> missions %s%n",
            getLocalName(), sinistre.id, sinistre.categorie, sinistre.niveauGravite, formater(sinistre.x), formater(sinistre.y), sinistre.listeMissions.keySet());
        journaliser(this, "NEW_INCIDENT", sinistre.id, "type=" + sinistre.categorie + " sev=" + sinistre.niveauGravite
            + " pos=(" + formater(sinistre.x) + "," + formater(sinistre.y) + ") missions=" + sinistre.listeMissions.size());

        for (Mission mis : sinistre.listeMissions.values()) {
            demarrerAppel(mis);
        }
    }

    private static String[] fonctionsRequises(String categorie) {
        switch (categorie) {
            case INCENDIE:
                return new String[]{ROLE_FEU, ROLE_SECURITE};
            case EFFONDREMENT:
                return new String[]{ROLE_SECOURS, ROLE_SECURITE, ROLE_SOINS};
            case MEDICALE:
            default:
                return new String[]{ROLE_SOINS};
        }
    }

    /** Services DF interrogés pour un rôle (les pompiers peuvent faire les premiers secours). */
    private static String[] servicesUtiles(String fonction) {
        switch (fonction) {
            case ROLE_FEU:
                return new String[]{SERVICE_FEU};
            case ROLE_SECOURS:
                return new String[]{SERVICE_SECOURS};
            case ROLE_SECURITE:
                return new String[]{SERVICE_SECURITE};
            case ROLE_SOINS:
            default:
                return new String[]{SERVICE_SOINS, SERVICE_SECOURS};
        }
    }

    //FIPA Contract Net

    private void demarrerAppel(Mission mis) {
        if (mis.estFinie() || mis.sinistre.termine) {
            return;
        }
        mis.numeroTour++;
        mis.etiquetteTour = mis.id + "#" + mis.numeroTour;
        mis.listeOffres.clear();
        mis.choixFait = false;
        mis.vehicule = null;
        mis.nombreRetours = 0;
        mis.refusOccupe = false;
        mis.situation = "CFP";

        List<AID> contactes = rechercher(this, servicesUtiles(mis.fonction));
        mis.nombreContactes = contactes.size();
        if (contactes.isEmpty()) {
            prevoirNouvelEssai(mis, "NO_UNIT_REGISTERED");
            return;
        }

        Incident sinistre = mis.sinistre;
        ACLMessage appel = creerMessage(ACLMessage.CFP, null, mis.id,
            composer(TACHE, mis.id, mis.fonction, sinistre.categorie, sinistre.niveauGravite, sinistre.x, sinistre.y));
        for (AID a : contactes) {
            appel.addReceiver(a);
        }
        appel.setProtocol(FIPANames.InteractionProtocol.FIPA_CONTRACT_NET);
        appel.setReplyWith(mis.etiquetteTour);
        appel.setReplyByDate(new Date(System.currentTimeMillis() + DELAI_APPEL_MS));
        send(appel);

        journaliser(this, "CFP_SENT", sinistre.id, "mission=" + mis.id + " tour=" + mis.numeroTour + " candidats=" + contactes.size());

        final int numeroTour = mis.numeroTour;
        addBehaviour(new WakerBehaviour(this, DELAI_APPEL_MS) {
            @Override
            protected void onWake() {
                choisirMeilleur(mis, numeroTour);
            }
        });
    }

    private void gererProposition(ACLMessage message_recu) {
        // PROPOSAL|idMission|x|y|eta|charge|match|etat
        String[] morceaux = decouper(message_recu.getContent());
        Mission mis = morceaux.length > 1 ? listeMissions.get(morceaux[1]) : null;

        if (mis == null || mis.choixFait || !mis.etiquetteTour.equals(message_recu.getInReplyTo()) || morceaux.length < 7) {
            // Proposition hors délai ou d'un ancien tour : rejet poli pour libérer l'unité
            ACLMessage refus = message_recu.createReply();
            refus.setPerformative(ACLMessage.REJECT_PROPOSAL);
            refus.setContent(composer("EXPIRED", morceaux.length > 1 ? morceaux[1] : "?"));
            send(refus);
            return;
        }

        double vehiculeX = enReel(morceaux[2]);
        double vehiculeY = enReel(morceaux[3]);
        double tempsArrivee = enReel(morceaux[4]);
        double occupation = enReel(morceaux[5]);
        double compatibilite = enReel(morceaux[6]) / 10.0;
        double ecart = Math.hypot(vehiculeX - mis.sinistre.x, vehiculeY - mis.sinistre.y);

        double score = score(compatibilite, ecart, tempsArrivee, occupation, mis.sinistre.niveauGravite);
        mis.listeOffres.add(new Offre(message_recu, message_recu.getSender(), ecart, tempsArrivee, occupation, compatibilite, score));
        mis.nombreRetours++;

        System.out.printf("[%s]   PROPOSE de %-8s pour %s : dist=%s eta=%s charge=%s match=%s -> U=%s%n",
            getLocalName(), message_recu.getSender().getLocalName(), mis.id, formater(ecart), formater(tempsArrivee), formater(occupation), formater(compatibilite), formater(score));

        if (mis.nombreRetours >= mis.nombreContactes) {
            choisirMeilleur(mis, mis.numeroTour); // tout le monde a répondu : inutile d'attendre le délai
        }
    }

    private void gererRefus(ACLMessage message_recu) {
        Mission mis = listeMissions.get(message_recu.getConversationId());
        if (mis == null || mis.choixFait || !mis.etiquetteTour.equals(message_recu.getInReplyTo())) {
            return;
        }
        String[] morceaux = decouper(message_recu.getContent());
        if (morceaux.length > 0 && RESERVE.equals(morceaux[0])) {
            mis.refusOccupe = true;
        }
        mis.nombreRetours++;
        if (mis.nombreRetours >= mis.nombreContactes) {
            choisirMeilleur(mis, mis.numeroTour);
        }
    }

    //Fonction d'utilité
    static double score(double compatibilite, double ecart, double tempsArrivee, double occupation, int niveauGravite) {
        double priorite = 1.0 + POIDS_GRAVITE * (niveauGravite - 1) / 4.0;     // 1 (g=1) .. 2 (g=5)
        double tempsReduit = Math.min(tempsArrivee / TEMPS_MAX, 1.0);
        return POIDS_COMPATIBILITE * compatibilite
            - POIDS_DISTANCE * (ecart / DIST_MAXIMALE)
            - POIDS_TEMPS * priorite * tempsReduit
            - POIDS_CHARGE * occupation;
    }

    private void choisirMeilleur(Mission mis, int numeroTour) {
        if (mis.numeroTour != numeroTour || mis.choixFait || mis.estFinie()) {
            return;
        }
        mis.choixFait = true;

        if (mis.listeOffres.isEmpty()) {
            if (mis.refusOccupe) {
                // des unités libres négocient un autre incident : nouvel essai très rapide
                prevoirNouvelEssai(mis, "UNITS_RESERVED", DELAI_RELANCE_RESERVE_MS);
            } else {
                prevoirNouvelEssai(mis, "NO_PROPOSALS", DELAI_RELANCE_MS);
            }
            return;
        }

        Offre meilleure = mis.listeOffres.get(0);
        for (Offre offre : mis.listeOffres) {
            if (offre.score > meilleure.score) {
                meilleure = offre;
            }
        }

        if (meilleure.score < SCORE_MINIMUM && mis.nbEssais < LIMITE_ESSAIS) {
            // Aucune offre acceptable : rejet de toutes les offres et mise en attente
            for (Offre offre : mis.listeOffres) {
                ACLMessage refus = offre.message_recu.createReply();
                refus.setPerformative(ACLMessage.REJECT_PROPOSAL);
                refus.setContent(composer("LOW_UTILITY", mis.id));
                send(refus);
            }
            prevoirNouvelEssai(mis, "LOW_UTILITY");
            return;
        }

        StringBuilder resume = new StringBuilder();
        for (Offre offre : mis.listeOffres) {
            ACLMessage reponse = offre.message_recu.createReply();
            if (offre == meilleure) {
                reponse.setPerformative(ACLMessage.ACCEPT_PROPOSAL);
                reponse.setContent(composer("SELECTED", mis.id));
            } else {
                reponse.setPerformative(ACLMessage.REJECT_PROPOSAL);
                reponse.setContent(composer("NOT_SELECTED", mis.id));
            }
            send(reponse);
            resume.append(offre.vehicule.getLocalName()).append(':').append(formater(offre.score)).append(' ');
        }

        boolean dejaEuVehicule = mis.dejaDonnee;
        mis.dejaDonnee = true;
        mis.vehicule = meilleure.vehicule;
        mis.situation = "ASSIGNED";

        // REQUEST : ALLER_VERS|idMission|x|y|gravite|resteAFaire|acces
        // acces=0 : l'ambulance doit attendre que la police sécurise le bâtiment effondré
        int autorisation = (ROLE_SOINS.equals(mis.fonction) && EFFONDREMENT.equals(mis.sinistre.categorie)
            && !mis.sinistre.zoneSecurisee) ? 0 : 1;
        ACLMessage demande = creerMessage(ACLMessage.REQUEST, meilleure.vehicule, mis.id,
            composer(ALLER_VERS, mis.id, mis.sinistre.x, mis.sinistre.y, mis.sinistre.niveauGravite, mis.resteAFaire, autorisation));
        demande.setProtocol(FIPANames.InteractionProtocol.FIPA_REQUEST);
        send(demande);

        System.out.printf("[%s] %s %s -> %s (U=%s) | offres : %s%n", getLocalName(),
            dejaEuVehicule ? "REAFFECTATION" : "Affectation", mis.id,
            meilleure.vehicule.getLocalName(), formater(meilleure.score), resume.toString().trim());
        journaliser(this, dejaEuVehicule ? "REASSIGNED" : "ASSIGNED", mis.sinistre.id, "mission=" + mis.id
            + " unite=" + meilleure.vehicule.getLocalName() + " U=" + formater(meilleure.score)
            + " offres=[" + resume.toString().trim() + "]");

        solliciterPassage(mis);

        // Les unités rejetées sont de nouveau libres : elles peuvent servir une mission en attente
        for (Offre offre : mis.listeOffres) {
            if (offre != meilleure) {
                reessayerPour(offre.vehicule);
            }
        }
    }

    private void prevoirNouvelEssai(Mission mis, String motif) {
        prevoirNouvelEssai(mis, motif, DELAI_RELANCE_MS);
    }

    private void prevoirNouvelEssai(Mission mis, String motif, long attenteMs) {
        mis.situation = "WAITING_UNIT";
        if (!"UNITS_RESERVED".equals(motif)) {
            mis.nbEssais++;
        }
        if (mis.nbEssais > NB_ESSAIS_MAX) {
            mis.situation = "FAILED";
            System.out.printf("[%s] Mission %s ABANDONNEE (aucune unité après %d essais)%n",
                getLocalName(), mis.id, NB_ESSAIS_MAX);
            journaliser(this, "MISSION_FAILED", mis.sinistre.id, "mission=" + mis.id + " raison=" + motif);
            if (ROLE_SECURITE.equals(mis.fonction)) {
                // pas de police : on n'empêche pas indéfiniment l'accès (évite un interblocage)
                mis.sinistre.zoneSecurisee = true;
                autoriserEntree(mis.sinistre);
            }
            controlerFin(mis.sinistre);
            return;
        }
        System.out.printf("[%s] %s : %s -> mise en attente (essai %d/%d)%n",
            getLocalName(), mis.id, motif, mis.nbEssais, NB_ESSAIS_MAX);
        journaliser(this, motif, mis.sinistre.id, "mission=" + mis.id + " essai=" + mis.nbEssais);

        final int numeroTour = mis.numeroTour;
        addBehaviour(new WakerBehaviour(this, attenteMs) {
            @Override
            protected void onWake() {
                if ("WAITING_UNIT".equals(mis.situation) && mis.numeroTour == numeroTour) {
                    demarrerAppel(mis);
                }
            }
        });
    }

    //Suivi des missions

    private void actualiserEtat(ACLMessage message_recu, String[] morceaux) {
        // STATUS|idMission|CODE|x|y[|extra]
        if (morceaux.length < 3) {
            return;
        }
        String codeEtat = morceaux[2];
        String vehicule = message_recu.getSender().getLocalName();

        if (ETAT_LIBRE.equals(codeEtat)) {
            reessayerPour(message_recu.getSender());
            return;
        }

        Mission mis = listeMissions.get(morceaux[1]);
        if (mis == null) {
            return;
        }
        if (!message_recu.getSender().equals(mis.vehicule)) {
            journaliser(this, "STALE_STATUS", mis.sinistre.id, "mission=" + mis.id + " de=" + vehicule + " code=" + codeEtat);
            return;
        }
        Incident sinistre = mis.sinistre;
        String position = morceaux.length >= 5 ? "(" + morceaux[3] + "," + morceaux[4] + ")" : "";

        switch (codeEtat) {
            case ETAT_ARRIVE:
                mis.situation = "ON_SCENE";
                System.out.printf("[%s] %s : %s arrivé sur place %s%n", getLocalName(), mis.id, vehicule, position);
                journaliser(this, "ARRIVED", sinistre.id, "mission=" + mis.id + " unite=" + vehicule + " pos=" + position);
                break;
            case ETAT_ZONE_SECURISEE:
                sinistre.zoneSecurisee = true;
                System.out.printf("[%s] %s : périmètre sécurisé par %s%n", getLocalName(), sinistre.id, vehicule);
                journaliser(this, "PERIMETER_SECURED", sinistre.id, "mission=" + mis.id + " unite=" + vehicule);
                autoriserEntree(sinistre);
                break;
            case ETAT_FINI:
                mis.situation = "DONE";
                System.out.printf("[%s] %s terminée par %s%n", getLocalName(), mis.id, vehicule);
                journaliser(this, "MISSION_DONE", sinistre.id, "mission=" + mis.id + " unite=" + vehicule);
                controlerFin(sinistre);
                break;
            case ETAT_ABANDON:
                mis.resteAFaire = morceaux.length >= 6 ? enEntier(morceaux[5]) : -1;
                mis.vehicule = null;
                System.out.printf("[%s] ABANDON de %s sur %s (travail restant=%d) -> réaffectation%n",
                    getLocalName(), vehicule, mis.id, mis.resteAFaire);
                journaliser(this, "ABORT", sinistre.id, "mission=" + mis.id + " unite=" + vehicule
                    + " reste=" + mis.resteAFaire);
                demarrerAppel(mis);
                break;
            default:
                break;
        }
    }

    /*
     Une unité redevient libre (retour à la base, ou proposition rejetée) : relance immédiate
     des seules missions en attente qu'elle sait faire (vérifié par une recherche DF)
     une seule mission par rôle, la plus grave d'abord.
     */
    private void reessayerPour(AID vehiculeLibre) {
        Map<String, Boolean> aptitudes = new java.util.HashMap<>();
        List<Mission> listeARelancer = new ArrayList<>();
        for (Mission mis : listeMissions.values()) {
            if (!"WAITING_UNIT".equals(mis.situation)) {
                continue;
            }
            boolean capable = aptitudes.computeIfAbsent(mis.fonction,
                fonctionCherchee -> rechercher(this, servicesUtiles(fonctionCherchee)).contains(vehiculeLibre));
            if (capable) {
                listeARelancer.add(mis);
            }
        }
        listeARelancer.sort((a, b) -> b.sinistre.niveauGravite != a.sinistre.niveauGravite
            ? b.sinistre.niveauGravite - a.sinistre.niveauGravite
            : Long.compare(a.sinistre.heureCreation, b.sinistre.heureCreation));
        java.util.Set<String> fonctionsRelancees = new java.util.HashSet<>();
        for (Mission mis : listeARelancer) {
            if (fonctionsRelancees.add(mis.fonction)) {
                System.out.printf("[%s] %s disponible -> relance de %s%n",
                    getLocalName(), vehiculeLibre.getLocalName(), mis.id);
                mis.nbEssais = Math.max(0, mis.nbEssais - 1); // relance événementielle : ne compte pas comme un essai
                demarrerAppel(mis);
            }
        }
    }

    private void gererEchec(ACLMessage message_recu) {
        Mission mis = listeMissions.get(message_recu.getConversationId());
        String vehicule = message_recu.getSender().getLocalName();
        if (mis != null && message_recu.getSender().equals(mis.vehicule) && "ASSIGNED".equals(mis.situation)) {
            // L'unité ne peut plus exécuter (déjà prise ailleurs) : réaffectation
            System.out.printf("[%s] FAILURE de %s pour %s -> réaffectation%n", getLocalName(), vehicule, mis.id);
            journaliser(this, "UNIT_FAILURE", mis.sinistre.id, "mission=" + mis.id + " unite=" + vehicule
                + " raison=" + message_recu.getContent());
            mis.vehicule = null;
            demarrerAppel(mis);
        } else {
            journaliser(this, "FAILURE", trouverIncident(message_recu.getConversationId()), "de=" + vehicule + " contenu=" + message_recu.getContent());
        }
    }

    private void autoriserEntree(Incident sinistre) {
        for (Mission mis : sinistre.listeMissions.values()) {
            if (ROLE_SOINS.equals(mis.fonction) && mis.vehicule != null && !mis.estFinie()) {
                send(creerMessage(ACLMessage.INFORM, mis.vehicule, mis.id, composer(ACCES_AUTORISE, mis.id)));
                journaliser(this, "ACCESS_GRANTED", sinistre.id, "mission=" + mis.id + " unite=" + mis.vehicule.getLocalName());
            }
        }
    }

    private void controlerFin(Incident sinistre) {
        if (sinistre.termine) {
            return;
        }
        boolean aEchoue = false;
        for (Mission mis : sinistre.listeMissions.values()) {
            if (!mis.estFinie()) {
                return;
            }
            if ("FAILED".equals(mis.situation)) {
                aEchoue = true;
            }
        }
        sinistre.termine = true;
        double dureeTotale = (System.currentTimeMillis() - sinistre.heureCreation) / 1000.0;
        if (aEchoue) {
            System.out.printf("[%s] *** Incident %s NON RESOLU ***%n", getLocalName(), sinistre.id);
            journaliser(this, "INCIDENT_UNRESOLVED", sinistre.id, "duree_s=" + formater(dureeTotale));
        } else {
            System.out.printf("[%s] *** Incident %s RESOLU en %s s ***%n", getLocalName(), sinistre.id, formater(dureeTotale));
            journaliser(this, "INCIDENT_RESOLVED", sinistre.id, "duree_s=" + formater(dureeTotale));
        }
    }

    private void solliciterPassage(Mission mis) {
        AID agentCirculation = rechercherUn(this, SERVICE_CIRCULATION);
        if (agentCirculation == null) {
            return;
        }
        ACLMessage demande = creerMessage(ACLMessage.REQUEST, agentCirculation, mis.id,
            composer(OUVRIR_PASSAGE, mis.id, mis.sinistre.x, mis.sinistre.y));
        demande.setProtocol(FIPANames.InteractionProtocol.FIPA_REQUEST);
        send(demande);
    }

    @Override
    protected void takeDown() {
        retirerService(this);
    }
}
