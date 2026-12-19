package projet;

import static projet.EmergencyOntology.*;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.TickerBehaviour;
import jade.core.behaviours.WakerBehaviour;
import jade.lang.acl.ACLMessage;

/**
 * Agent Camion de pompiers (services DF : FIRE, RESCUE).
 *
 * FSM : INACTIF -> EN_ROUTE -> ACTIF (extinction / sauvetage) -> RETOUR -> INACTIF
 *
 * Condition d'abandon : la réserve d'eau (100) diminue de EAU_CONSOMMEE par tick d'extinction.
 * Un feu demande (4 + gravité) ticks : un feu de gravité >= 3 vide la citerne avant la fin.
 * Le camion envoie alors INFORM  STATUS|mission|ABORT|x|y|resteAFaire  et rentre se recharger ;
 * le répartiteur réaffecte le travail restant à une autre unité.
 *
 * Arguments optionnels : x y (position de la caserne)
 */
public class PompiersAgent extends Agent {

    private enum EtatPompiers {
        INACTIF, EN_ROUTE, ACTIF, RETOUR
    }

    private static final long DUREE_TICK_MS = 500;
    private static final int CAPACITE_EAU = 100;
    private static final int EAU_CONSOMMEE = 15;
    private static final long DUREE_RESERVATION_MS = 4000;
    private static final int DUREE_FENETRE = 40;

    private EtatPompiers situation = EtatPompiers.INACTIF;
    private double x;
    private double y;
    private double departX = 50.0;
    private double departY = 50.0;
    private double cibleX;
    private double cibleY;
    private final double vitesseNormale = 4.5;
    private boolean passage = false;
    private int reserveEau = CAPACITE_EAU;

    private String missionEnCours = null;
    private String fonctionEnCours = null;
    private String finReservation = null;
    private int ticksManquants = 0;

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

        inscrireService(this, SERVICE_FEU, SERVICE_SECOURS);
        System.out.printf("[%s] Camion de pompiers pret en (%s, %s), eau=%d%%%n", getLocalName(), formater(x), formater(y), reserveEau);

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
                            System.out.printf("[%s] Mission acceptee pour %s%n", getLocalName(), message_recu.getConversationId());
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
                    System.err.printf("[%s] Message ignoree (%s) : %s%n", getLocalName(), e, message_recu.getContent());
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
        if (situation != EtatPompiers.INACTIF || finReservation != null || reserveEau < EAU_CONSOMMEE * 2) {
            boolean estReservee = situation == EtatPompiers.INACTIF && reserveEau >= EAU_CONSOMMEE * 2;
            reponse.setPerformative(ACLMessage.REFUSE);
            reponse.setContent(composer(estReservee ? RESERVE : OCCUPE, idMission));
            send(reponse);
            return;
        }

        double tempsArrivee = Math.hypot(sinistreX - x, sinistreY - y) / vitesseNormale;
        int compatibilite;
        if (ROLE_FEU.equals(fonction) || ROLE_SECOURS.equals(fonction)) {
            compatibilite = 10;
        } else {
            compatibilite = 4; // premiers secours (rôle MEDICAL) : possible mais pas idéal
        }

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
        if (situation != EtatPompiers.INACTIF || (finReservation != null && !finReservation.equals(idMission))) {
            ACLMessage echecMsg = demande.createReply();
            echecMsg.setPerformative(ACLMessage.FAILURE);
            echecMsg.setContent(composer(OCCUPE, idMission));
            send(echecMsg);
            return;
        }
        finReservation = null;
        missionEnCours = idMission;
        fonctionEnCours = fonctionDe(idMission);
        cibleX = enReel(morceaux[2]);
        cibleY = enReel(morceaux[3]);
        int niveauGravite = morceaux.length >= 5 ? enEntier(morceaux[4]) : 3;
        int charge_travail = morceaux.length >= 6 ? enEntier(morceaux[5]) : -1;
        ticksManquants = charge_travail > 0 ? charge_travail : dureeStandard(fonctionEnCours, niveauGravite);
        passage = false;
        situation = EtatPompiers.EN_ROUTE;
        System.out.printf("[%s] En route vers (%s, %s) pour %s (travail=%d ticks)%n",
            getLocalName(), formater(cibleX), formater(cibleY), idMission, ticksManquants);
    }

    private static int dureeStandard(String fonction, int niveauGravite) {
        if (ROLE_FEU.equals(fonction)) {
            return 4 + niveauGravite;
        }
        if (ROLE_SECOURS.equals(fonction)) {
            return 3 + niveauGravite;
        }
        return 6;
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
        listeEvenements[indiceEvenement++ % DUREE_FENETRE] = situation != EtatPompiers.INACTIF;

        switch (situation) {
            case EN_ROUTE:
                if (deplacer(cibleX, cibleY)) {
                    situation = EtatPompiers.ACTIF;
                    informerEtat(ETAT_ARRIVE, null);
                }
                break;
            case ACTIF:
                if (ROLE_FEU.equals(fonctionEnCours)) {
                    if (reserveEau < EAU_CONSOMMEE) {
                        // Condition d'abandon : citerne vide
                        System.out.printf("[%s] Réserve d'eau épuisée sur %s -> ABORT (reste %d ticks)%n",
                            getLocalName(), missionEnCours, ticksManquants);
                        informerEtat(ETAT_ABANDON, ticksManquants);
                        passage = false;
                        situation = EtatPompiers.RETOUR;
                        return;
                    }
                    reserveEau -= EAU_CONSOMMEE;
                }
                ticksManquants--;
                if (ticksManquants <= 0) {
                    informerEtat(ETAT_FINI, null);
                    passage = false;
                    situation = EtatPompiers.RETOUR;
                }
                break;
            case RETOUR:
                if (deplacer(departX, departY)) {
                    reserveEau = CAPACITE_EAU; // recharge à la caserne
                    missionEnCours = null;
                    fonctionEnCours = null;
                    situation = EtatPompiers.INACTIF;
                    System.out.printf("[%s] De retour à la caserne, citerne rechargée%n", getLocalName());
                    informerEtat(ETAT_LIBRE, null);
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

    private void informerEtat(String codeEtat, Integer complement) {
        AID repartiteur = rechercherUn(this, SERVICE_REPARTITION);
        if (repartiteur == null) {
            return;
        }
        String id = missionEnCours == null ? "-" : missionEnCours;
        String corps = complement == null ? composer(ETAT_UNITE, id, codeEtat, x, y) : composer(ETAT_UNITE, id, codeEtat, x, y, complement);
        send(creerMessage(ACLMessage.INFORM, repartiteur, id, corps));
    }

    @Override
    protected void takeDown() {
        retirerService(this);
    }
}
