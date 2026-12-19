package projet;

import static projet.EmergencyOntology.*;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.TickerBehaviour;
import jade.core.behaviours.WakerBehaviour;
import jade.lang.acl.ACLMessage;

/**
 * Agent Unité de police (services DF : CROWD_CONTROL, PERIMETER).
 *
 * FSM : PATROUILLE -> EN_ROUTE -> SECURISATION -> RETOUR -> PATROUILLE
 * En PATROUILLE l'unité tourne autour de son secteur (coordonnées dynamiques).
 * À l'arrivée elle envoie PERIMETER_SECURED : le répartiteur débloque alors
 * l'accès des ambulances en attente près d'un bâtiment effondré.
 *
 * Arguments optionnels : x y (centre du secteur de patrouille)
 */
public class PoliceAgent extends Agent {

    private enum Etat {
        PATROUILLE, EN_ROUTE, SECURISATION, RETOUR
    }

    private static final long DUREE_TICK_MS = 500;
    private static final int TICKS_SECURISATION = 10;
    private static final double RAYON_RONDE = 8.0;
    private static final long DUREE_RESERVATION_MS = 4000;
    private static final int DUREE_FENETRE = 40;

    private Etat situation = Etat.PATROUILLE;
    private double x;
    private double y;
    private double origineX = 75.0;
    private double origineY = 25.0;
    private double cibleX;
    private double cibleY;
    private final double vitesseNormale = 6.0;
    private boolean passage = false;
    private double angleRonde = 0.0;

    private String missionEnCours = null;
    private String finReservation = null;
    private int ticksManquants = 0;

    private final boolean[] listeEvenements = new boolean[DUREE_FENETRE];
    private int indiceEvenement = 0;

    @Override
    protected void setup() {
        Object[] args = getArguments();
        if (args != null && args.length >= 2) {
            origineX = enReel(args[0].toString());
            origineY = enReel(args[1].toString());
        }
        x = origineX;
        y = origineY;

        inscrireService(this, SERVICE_FOULE, SERVICE_SECURITE);
        System.out.printf("[%s] Police prête en (%s, %s), état=%s%n", getLocalName(), formater(x), formater(y), situation);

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
                            System.out.printf("[%s] Mission périmètre acceptée pour %s%n", getLocalName(), message_recu.getConversationId());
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
                        default:
                            break;
                    }
                } catch (RuntimeException e) {
                    System.err.printf("[%s] Message ignoré (%s) : %s%n", getLocalName(), e, message_recu.getContent());
                }
            }
        });

        addBehaviour(new TickerBehaviour(this, DUREE_TICK_MS) {
            @Override
            protected void onTick() {
                actualiserPosition();
            }
        });
    }

    private void repondreAppel(ACLMessage appel) {
        // TASK|idMission|role|type|gravite|x|y
        String[] morceaux = decouper(appel.getContent());
        if (morceaux.length < 7) {
            return;
        }
        String idMission = morceaux[1];
        String fonction = morceaux[2];
        double sinistreX = enReel(morceaux[5]);
        double sinistreY = enReel(morceaux[6]);

        ACLMessage reponse = appel.createReply();
        if (situation != Etat.PATROUILLE || finReservation != null) {
            boolean estReservee = situation == Etat.PATROUILLE;
            reponse.setPerformative(ACLMessage.REFUSE);
            reponse.setContent(composer(estReservee ? RESERVE : OCCUPE, idMission));
            send(reponse);
            return;
        }

        double tempsArrivee = Math.hypot(sinistreX - x, sinistreY - y) / vitesseNormale;
        int compatibilite = ROLE_SECURITE.equals(fonction) ? 10 : 2;

        reponse.setPerformative(ACLMessage.PROPOSE);
        reponse.setContent(composer(PROPOSITION, idMission, x, y, tempsArrivee, occupation(), compatibilite, situation.name()));
        send(reponse);

        finReservation = idMission;
        addBehaviour(new WakerBehaviour(this, DUREE_RESERVATION_MS) {
            @Override
            protected void onWake() {
                if (idMission.equals(finReservation)) {
                    finReservation = null;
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
        if (situation != Etat.PATROUILLE || (finReservation != null && !finReservation.equals(idMission))) {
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
        ticksManquants = charge_travail > 0 ? charge_travail : TICKS_SECURISATION;
        passage = false;
        situation = Etat.EN_ROUTE;
        System.out.printf("[%s] En route vers (%s, %s) pour %s%n", getLocalName(), formater(cibleX), formater(cibleY), idMission);
    }

    private void gererInfo(ACLMessage message_recu) {
        String[] morceaux = decouper(message_recu.getContent());
        if (morceaux.length < 2 || !morceaux[1].equals(missionEnCours)) {
            return;
        }
        if (PASSAGE_OUVERT.equals(morceaux[0])) {
            passage = true;
        } else if (PASSAGE_EXPIRE.equals(morceaux[0])) {
            passage = false;
        }
    }

    private void actualiserPosition() {
        listeEvenements[indiceEvenement++ % DUREE_FENETRE] = situation != Etat.PATROUILLE;

        switch (situation) {
            case PATROUILLE:
                angleRonde += 0.25;
                deplacer(origineX + RAYON_RONDE * Math.cos(angleRonde),
                        origineY + RAYON_RONDE * Math.sin(angleRonde));
                break;
            case EN_ROUTE:
                if (deplacer(cibleX, cibleY)) {
                    situation = Etat.SECURISATION;
                    informerEtat(ETAT_ARRIVE);
                    informerEtat(ETAT_ZONE_SECURISEE);
                }
                break;
            case SECURISATION:
                ticksManquants--;
                if (ticksManquants <= 0) {
                    informerEtat(ETAT_FINI);
                    passage = false;
                    situation = Etat.RETOUR;
                }
                break;
            case RETOUR:
                if (deplacer(origineX, origineY)) {
                    missionEnCours = null;
                    situation = Etat.PATROUILLE;
                    System.out.printf("[%s] Reprise de la patrouille%n", getLocalName());
                    informerEtat(ETAT_LIBRE);
                }
                break;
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
