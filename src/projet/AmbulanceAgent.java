package projet;

import static projet.EmergencyOntology.*;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.TickerBehaviour;
import jade.core.behaviours.WakerBehaviour;
import jade.lang.acl.ACLMessage;

/**
 * Agent Ambulance (service DF : MEDICAL).
 *
 * FSM : INACTIF -> EN_ROUTE -> [ATTENTE_ACCES] -> SUR_PLACE -> [TRANSPORT] -> RETOUR -> INACTIF
 *   - ATTENTE_ACCES : bâtiment effondré pas encore sécurisé par la police
 *   - TRANSPORT     : vers l'hôpital indiqué par le Coordinateur médical
 *
 * Arguments optionnels : x y (position de la base)
 */
public class AmbulanceAgent extends Agent {

    private enum EtatAmbulance {
        INACTIF, EN_ROUTE, ATTENTE_ACCES, SUR_PLACE, TRANSPORT, RETOUR
    }

    private static final long DUREE_TICK_MS = 500;
    private static final int TICKS_SOINS = 6;           // 3 s de soins sur place
    private static final int MAX_ATTENTE_ACCES = 20;    // 10 s max : évite un interblocage si pas de police
    private static final int MAX_ATTENTE_HOPITAL = 10;  // 5 s max pour la réponse du coordinateur
    private static final long DUREE_RESERVATION_MS = 4000;    // durée de validité d'une proposition
    private static final int DUREE_FENETRE = 40;              // charge = occupation sur les 40 derniers ticks

    private EtatAmbulance situation = EtatAmbulance.INACTIF;
    private double x;
    private double y;
    private double departX = 20.0;
    private double departY = 20.0;
    private double cibleX;
    private double cibleY;
    private double posHopitalX;
    private double posHopitalY;
    private String nomHopital = null;
    private final double vitesseNormale = 5.0; // unités de grille par tick
    private boolean passage = false;

    private String missionEnCours = null;
    private String finReservation = null;     // mission pour laquelle une proposition est en cours
    private boolean entreePermise = true;
    private boolean tempsAttenteHopital = false;
    private int ticksManquants = 0;
    private int cptAttente = 0;

    private final boolean[] listeEvenements = new boolean[DUREE_FENETRE];
    private int indiceEvenement = 0;

    @Override
    protected void setup() {
        Object[] args = getArguments();
        if (args != null && args.length >= 2) {
            departX = enReel(args[0].toString());
            departY = enReel(args[1].toString());
        }
        x = departX;
        y = departY;

        inscrireService(this, SERVICE_SOINS);
        System.out.printf("[%s] Ambulance prête en (%s, %s), état=%s%n", getLocalName(), formater(x), formater(y), situation);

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
                        case ACLMessage.CFP:
                            repondreAppel(message_recu);
                            break;
                        case ACLMessage.ACCEPT_PROPOSAL:
                            System.out.printf("[%s] Proposition acceptée pour %s%n", getLocalName(), message_recu.getConversationId());
                            break;
                        case ACLMessage.REJECT_PROPOSAL:
                            if (message_recu.getConversationId() != null && message_recu.getConversationId().equals(finReservation)) {
                                finReservation = null;
                            }
                            break;
                        case ACLMessage.REQUEST:
                            gererRequete(message_recu);
                            break;
                        case ACLMessage.INFORM:
                            gererInfo(message_recu);
                            break;
                        case ACLMessage.FAILURE:
                            gererPanne(message_recu);
                            break;
                        default:
                            break;
                    }
                } catch (RuntimeException e) {
                    System.err.printf("[%s] Message ignoré (%s) : %s%n", getLocalName(), e, message_recu.getContent());
                }
            }
        });

        // Déplacement incrémental + FSM à chaque tick
        addBehaviour(new TickerBehaviour(this, DUREE_TICK_MS) {
            @Override
            protected void onTick() {
                actualiserPosition();
            }
        });
    }

    // ---------------------------------------------------------------- Contract Net

    private void repondreAppel(ACLMessage appel) {
        // TASK|idMission|role|type|gravite|x|y
        String[] morceaux = decouper(appel.getContent());
        if (morceaux.length < 7) {
            return;
        }
        String idMission = morceaux[1];
        String fonction = morceaux[2];
        String categorie = morceaux[3];
        double sinistreX = enReel(morceaux[5]);
        double sinistreY = enReel(morceaux[6]);

        ACLMessage reponse = appel.createReply();
        if (situation != EtatAmbulance.INACTIF || finReservation != null) {
            boolean estReservee = situation == EtatAmbulance.INACTIF;
            reponse.setPerformative(ACLMessage.REFUSE);
            reponse.setContent(composer(estReservee ? RESERVE : OCCUPE, idMission));
            send(reponse);
            return;
        }

        double tempsArrivee = Math.hypot(sinistreX - x, sinistreY - y) / vitesseNormale;
        int compatibilite = ROLE_SOINS.equals(fonction) ? (MEDICALE.equals(categorie) ? 10 : 9) : 3;

        reponse.setPerformative(ACLMessage.PROPOSE);
        reponse.setContent(composer(PROPOSITION, idMission, x, y, tempsArrivee, occupation(), compatibilite, situation.name()));
        send(reponse);

        // Réservation : on ne propose pas à deux incidents en même temps (évite la double affectation)
        finReservation = idMission;
        addBehaviour(new WakerBehaviour(this, DUREE_RESERVATION_MS) {
            @Override
            protected void onWake() {
                if (idMission.equals(finReservation)) {
                    finReservation = null; // le répartiteur n'a jamais confirmé : on se libère
                }
            }
        });
    }

    private void gererRequete(ACLMessage demande) {
        // ALLER_VERS|idMission|x|y|gravite|travail|acces
        String[] morceaux = decouper(demande.getContent());
        if (morceaux.length < 4 || !ALLER_VERS.equals(morceaux[0])) {
            return;
        }
        String idMission = morceaux[1];
        if (situation != EtatAmbulance.INACTIF || (finReservation != null && !finReservation.equals(idMission))) {
            ACLMessage echecMsg = demande.createReply();
            echecMsg.setPerformative(ACLMessage.FAILURE);
            echecMsg.setContent(composer(OCCUPE, idMission));
            send(echecMsg);
            return;
        }
        finReservation = null;
        missionEnCours = idMission;
        cibleX = enReel(morceaux[2]);
        cibleY = enReel(morceaux[3]);
        int charge_travail = morceaux.length >= 6 ? enEntier(morceaux[5]) : -1;
        ticksManquants = charge_travail > 0 ? charge_travail : TICKS_SOINS;
        entreePermise = morceaux.length < 7 || "1".equals(morceaux[6]);
        nomHopital = null;
        tempsAttenteHopital = false;
        passage = false;
        situation = EtatAmbulance.EN_ROUTE;
        System.out.printf("[%s] En route vers (%s, %s) pour %s%n", getLocalName(), formater(cibleX), formater(cibleY), idMission);
    }

    private void gererInfo(ACLMessage message_recu) {
        String[] morceaux = decouper(message_recu.getContent());
        if (morceaux.length < 2 || !morceaux[1].equals(missionEnCours)) {
            return;
        }
        switch (morceaux[0]) {
            case PASSAGE_OUVERT:
                passage = true;
                break;
            case PASSAGE_EXPIRE:
                passage = false;
                break;
            case ACCES_AUTORISE:
                entreePermise = true;
                break;
            case HOPITAL:
                // HOSPITAL|idMission|nom|x|y|litsRestants
                if (tempsAttenteHopital && morceaux.length >= 5) {
                    nomHopital = morceaux[2];
                    posHopitalX = enReel(morceaux[3]);
                    posHopitalY = enReel(morceaux[4]);
                    tempsAttenteHopital = false;
                    situation = EtatAmbulance.TRANSPORT;
                    System.out.printf("[%s] Transport du patient vers %s%n", getLocalName(), nomHopital);
                }
                break;
            default:
                break;
        }
    }

    private void gererPanne(ACLMessage message_recu) {
        String[] morceaux = decouper(message_recu.getContent());
        if (morceaux.length >= 2 && PAS_DE_LIT.equals(morceaux[0]) && tempsAttenteHopital) {
            System.out.printf("[%s] Aucun lit disponible : soins sur place, retour base%n", getLocalName());
            tempsAttenteHopital = false;
            situation = EtatAmbulance.RETOUR;
        }
    }

    // ---------------------------------------------------------------- FSM

    private void actualiserPosition() {
        listeEvenements[indiceEvenement++ % DUREE_FENETRE] = situation != EtatAmbulance.INACTIF;

        switch (situation) {
            case EN_ROUTE:
                if (deplacer(cibleX, cibleY)) {
                    informerEtat(ETAT_ARRIVE);
                    if (entreePermise) {
                        situation = EtatAmbulance.SUR_PLACE;
                    } else {
                        situation = EtatAmbulance.ATTENTE_ACCES;
                        cptAttente = 0;
                        System.out.printf("[%s] Sur %s : attente de sécurisation du périmètre%n", getLocalName(), missionEnCours);
                    }
                }
                break;
            case ATTENTE_ACCES:
                if (entreePermise || ++cptAttente >= MAX_ATTENTE_ACCES) {
                    if (!entreePermise) {
                        System.out.printf("[%s] Délai d'attente dépassé, intervention quand même%n", getLocalName());
                    }
                    situation = EtatAmbulance.SUR_PLACE;
                }
                break;
            case SUR_PLACE:
                if (!tempsAttenteHopital) {
                    ticksManquants--;
                    if (ticksManquants <= 0) {
                        informerEtat(ETAT_FINI);
                        tempsAttenteHopital = chercherHopital();
                        cptAttente = 0;
                        if (!tempsAttenteHopital) {
                            situation = EtatAmbulance.RETOUR;
                        }
                    }
                } else if (++cptAttente >= MAX_ATTENTE_HOPITAL) {
                    tempsAttenteHopital = false;
                    situation = EtatAmbulance.RETOUR;
                }
                break;
            case TRANSPORT:
                if (deplacer(posHopitalX, posHopitalY)) {
                    System.out.printf("[%s] Patient admis à %s%n", getLocalName(), nomHopital);
                    situation = EtatAmbulance.RETOUR;
                }
                break;
            case RETOUR:
                if (deplacer(departX, departY)) {
                    situation = EtatAmbulance.INACTIF;
                    missionEnCours = null;
                    passage = false;
                    System.out.printf("[%s] De retour à la base, état=INACTIF%n", getLocalName());
                    informerEtat(ETAT_LIBRE);
                }
                break;
            case INACTIF:
            default:
                break;
        }
    }

    private boolean deplacer(double versX, double versY) {
        double v = passage ? vitesseNormale * 1.5 : vitesseNormale;
        double dx = versX - x;
        double dy = versY - y;
        double ecart = Math.hypot(dx, dy);
        if (ecart <= v) {
            x = versX;
            y = versY;
            return true;
        }
        x += (dx / ecart) * v;
        y += (dy / ecart) * v;
        return false;
    }

    private double occupation() {
        int taux = 0;
        for (boolean b : listeEvenements) {
            if (b) {
                taux++;
            }
        }
        return taux / (double) DUREE_FENETRE;
    }

    private boolean chercherHopital() {
        AID coordinateur = rechercherUn(this, SERVICE_COORD_SOINS);
        if (coordinateur == null) {
            return false;
        }
        send(creerMessage(ACLMessage.REQUEST, coordinateur, missionEnCours, composer(CHEMIN_HOPITAL, missionEnCours, x, y)));
        return true;
    }

    private void informerEtat(String codeEtat) {
        AID repartiteur = rechercherUn(this, SERVICE_REPARTITION);
        if (repartiteur == null) {
            return;
        }
        String id = missionEnCours == null ? "-" : missionEnCours;
        send(creerMessage(ACLMessage.INFORM, repartiteur, id, composer(ETAT_UNITE, id, codeEtat, x, y)));
    }

    @Override
    protected void takeDown() {
        retirerService(this);
    }
}
