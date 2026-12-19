package projet;

import jade.core.AID;
import jade.core.Agent;
import jade.domain.DFService;
import jade.domain.FIPAAgentManagement.DFAgentDescription;
import jade.domain.FIPAAgentManagement.ServiceDescription;
import jade.domain.FIPAException;
import jade.lang.acl.ACLMessage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Ontologie de domaine "EmergencyOntology".
 *
 * Elle définit le VOCABULAIRE commun utilisé dans le contenu des messages FIPA-ACL :
 *  - Concepts   : types d'incident, rôles de mission, services DF
 *  - Prédicats  : ALERT, PROPOSAL, STATUS, HOSPITAL, PASSAGE_OUVERT ...
 *  - Actions    : ALLER_VERS, OUVRIR_PASSAGE, CHEMIN_HOPITAL
 *
 * Format du contenu : PREDICAT|champ1|champ2|...  (séparateur '|')
 * Les nombres sont TOUJOURS écrits avec Locale.US ("30.00" et non "30,00"),
 * sinon Double.parseDouble plante sur un Windows configuré en français.
 *
 * Cette classe ne contient AUCUN état partagé (seulement des constantes et des
 * fonctions utilitaires) : toutes les données (coordonnées, statuts...) circulent
 * exclusivement par messages ACL.
 */
public final class EmergencyOntology {

    private EmergencyOntology() {
    }

    public static final String NOM_ONTOLOGIE = "EmergencyOntology";
    public static final String LANGAGE = "SRUU-text";
    public static final String SEPARATEUR = "|";

    // ---------- Concepts : types d'incident ----------
    public static final String INCENDIE = "FIRE";
    public static final String MEDICALE = "MEDICAL";
    public static final String EFFONDREMENT = "STRUCTURAL_COLLAPSE";
    public static final String[] TYPES_INCIDENT = {INCENDIE, MEDICALE, EFFONDREMENT};

    // ---------- Services DF (pages jaunes) ----------
    public static final String SERVICE_REPARTITION = "DISPATCH";
    public static final String SERVICE_JOURNAL = "LOGGER";
    public static final String SERVICE_CIRCULATION = "TRAFFIC";
    public static final String SERVICE_COORD_SOINS = "MEDICAL_COORD";
    public static final String SERVICE_CAPTEUR = "SENSOR";
    public static final String SERVICE_SOINS = "MEDICAL";
    public static final String SERVICE_FEU = "FIRE";
    public static final String SERVICE_SECOURS = "RESCUE";
    public static final String SERVICE_SECURITE = "PERIMETER";
    public static final String SERVICE_FOULE = "CROWD_CONTROL";
    public static final String[] SERVICES_TERRAIN = {
        SERVICE_SOINS, SERVICE_FEU, SERVICE_SECOURS, SERVICE_SECURITE, SERVICE_FOULE
    };

    // ---------- Rôles de mission (un incident = une ou plusieurs missions) ----------
    public static final String ROLE_FEU = "FIRE";
    public static final String ROLE_SECOURS = "RESCUE";
    public static final String ROLE_SOINS = "MEDICAL";
    public static final String ROLE_SECURITE = "PERIMETER";

    // ---------- Prédicats / actions (1er champ du contenu) ----------
    public static final String ALERTE = "ALERT";                 // Capteur -> Répartiteur
    public static final String TACHE = "TASK";                   // CFP Répartiteur -> unités
    public static final String PROPOSITION = "PROPOSAL";           // PROPOSE unité -> Répartiteur
    public static final String ALLER_VERS = "MOVE_TO";             // REQUEST Répartiteur -> unité
    public static final String ETAT_UNITE = "STATUS";               // INFORM unité -> Répartiteur
    public static final String OCCUPE = "BUSY";                   // REFUSE / FAILURE unité
    public static final String RESERVE = "RESERVED";           // REFUSE : libre mais offre en cours ailleurs
    public static final String OUVRIR_PASSAGE = "OPEN_CORRIDOR"; // REQUEST Répartiteur -> Trafic
    public static final String PASSAGE_OUVERT = "CORRIDOR_OPEN"; // INFORM Trafic -> unités
    public static final String PASSAGE_EXPIRE = "CORRIDOR_EXPIRED";
    public static final String CHEMIN_HOPITAL = "ROUTE_HOSPITAL";   // REQUEST Ambulance -> Coord. médical
    public static final String HOPITAL = "HOSPITAL";               // INFORM Coord. médical -> Ambulance
    public static final String PAS_DE_LIT = "NO_BEDS";                 // FAILURE Coord. médical -> Ambulance
    public static final String HOPITAL_PLEIN = "HOSPITAL_SATURATION"; // INFORM Coord. -> Répartiteur
    public static final String ACCES_AUTORISE = "ACCESS_GRANTED";   // INFORM Répartiteur -> Ambulance

    // ---------- Codes de statut (STATUS|idMission|CODE|x|y[|extra]) ----------
    public static final String ETAT_ARRIVE = "ARRIVED";
    public static final String ETAT_FINI = "DONE";
    public static final String ETAT_ABANDON = "ABORT";
    public static final String ETAT_ZONE_SECURISEE = "PERIMETER_SECURED";
    public static final String ETAT_LIBRE = "AVAILABLE";

    // ======================================================================
    //  Construction / analyse du contenu
    // ======================================================================

    /** Construit un contenu "a|b|c" ; les double sont formatés avec Locale.US. */
    public static String composer(Object... elements) {
        StringBuilder texteBilan = new StringBuilder();
        for (int i = 0; i < elements.length; i++) {
            if (i > 0) {
                texteBilan.append(SEPARATEUR);
            }
            Object morceaux = elements[i];
            if (morceaux instanceof Double || morceaux instanceof Float) {
                texteBilan.append(String.format(Locale.US, "%.2f", ((Number) morceaux).doubleValue()));
            } else {
                texteBilan.append(morceaux);
            }
        }
        return texteBilan.toString();
    }

    public static String[] decouper(String texte) {
        if (texte == null || texte.isEmpty()) {
            return new String[0];
        }
        return texte.split("\\|", -1);
    }

    /** Lecture tolérante d'un nombre ("30.00" ou "30,00"). */
    public static double enReel(String chaine) {
        return Double.parseDouble(chaine.trim().replace(',', '.'));
    }

    public static int enEntier(String chaine) {
        return (int) Math.round(enReel(chaine));
    }

    /** Formatage d'un nombre pour l'affichage / le journal (toujours avec un point). */
    public static String formater(double v) {
        return String.format(Locale.US, "%.2f", v);
    }

    public static String idMission(String idIncident, String fonction) {
        return idIncident + ":" + fonction;
    }

    public static String trouverIncident(String idMission) {
        if (idMission == null) {
            return "UNKNOWN";
        }
        int i = idMission.lastIndexOf(':');
        return i < 0 ? idMission : idMission.substring(0, i);
    }

    public static String fonctionDe(String idMission) {
        if (idMission == null) {
            return "";
        }
        int i = idMission.lastIndexOf(':');
        return i < 0 ? "" : idMission.substring(i + 1);
    }

    /** Crée un message ACL déjà rattaché à l'ontologie. */
    public static ACLMessage creerMessage(int typeMessage, AID destinataire, String idConversation, String texte) {
        ACLMessage message_recu = new ACLMessage(typeMessage);
        if (destinataire != null) {
            message_recu.addReceiver(destinataire);
        }
        message_recu.setOntology(NOM_ONTOLOGIE);
        message_recu.setLanguage(LANGAGE);
        if (idConversation != null) {
            message_recu.setConversationId(idConversation);
        }
        message_recu.setContent(texte);
        return message_recu;
    }

    
    //  Pages jaunes (DF) : aucun nom d'agent n'est codé en dur
   
    public static void inscrireService(Agent agent, String... typesService) {
        DFAgentDescription description = new DFAgentDescription();
        description.setName(agent.getAID());
        for (String categorie : typesService) {
            ServiceDescription dfService = new ServiceDescription();
            dfService.setType(categorie);
            dfService.setName(agent.getLocalName() + "-" + categorie);
            dfService.addOntologies(NOM_ONTOLOGIE);
            description.addServices(dfService);
        }
        try {
            DFService.register(agent, description);
        } catch (FIPAException e) {
            System.err.printf("[%s] Echec d'enregistrement DF : %s%n", agent.getLocalName(), e.getMessage());
        }
    }

    public static void retirerService(Agent agent) {
        try {
            DFService.deregister(agent);
        } catch (Exception e) {
            // l'agent n'était pas (ou plus) enregistré : rien à faire
        }
    }

    public static List<AID> rechercher(Agent agent, String... typesService) {
        List<AID> resultats = new ArrayList<>();
        for (String categorie : typesService) {
            DFAgentDescription modele = new DFAgentDescription();
            ServiceDescription dfService = new ServiceDescription();
            dfService.setType(categorie);
            modele.addServices(dfService);
            try {
                DFAgentDescription[] resultat = DFService.search(agent, modele);
                if (resultat != null) {
                    for (DFAgentDescription delai : resultat) {
                        if (!resultats.contains(delai.getName())) {
                            resultats.add(delai.getName());
                        }
                    }
                }
            } catch (FIPAException e) {
                System.err.printf("[%s] Recherche DF (%s) impossible : %s%n",
                    agent.getLocalName(), categorie, e.getMessage());
            }
        }
        return resultats;
    }

    public static AID rechercherUn(Agent agent, String typeService) {
        List<AID> resultat = rechercher(agent, typeService);
        return resultat.isEmpty() ? null : resultat.get(0);
    }

    /*
      Envoie un événement au Logger (INFORM  EVENT|idIncident|details).
      details : texte libre "cle=valeur cle=valeur" (sans '|').
     */
    
    public static void journaliser(Agent agent, String typeEvenement, String idIncident, String infos) {
        AID journal = rechercherUn(agent, SERVICE_JOURNAL);
        if (journal == null) {
            return;
        }
        String texteSur = infos == null ? "" : infos.replace('|', '/');
        agent.send(creerMessage(ACLMessage.INFORM, journal, idIncident, composer(typeEvenement, idIncident, texteSur)));
    }
}
