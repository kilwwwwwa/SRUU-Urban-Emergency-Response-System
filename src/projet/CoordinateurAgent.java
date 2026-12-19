package projet;

import static projet.EmergencyOntology.*;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.WakerBehaviour;
import jade.lang.acl.ACLMessage;
import java.util.ArrayList;
import java.util.List;

/*
 Agent Coordinateur médical (service DF : MEDICAL_COORD).
 Courtier entre ambulances et hôpitaux :
 - REQUEST CHEMIN_HOPITAL|mission|x|y  (envoyé par l'ambulance après les soins sur place)
 - -> INFORM HOSPITAL|mission|nom|hx|hy|litsRestants   (hôpital disponible le plus proche)
 - -> FAILURE PAS_DE_LIT|mission  + INFORM HOPITAL_PLEIN au Répartiteur si plus aucun lit
 Un lit est libéré automatiquement après DUREE_SEJOUR_MS (sortie du patient).
 */
public class CoordinateurAgent extends Agent {

    private static final long DUREE_SEJOUR_MS = 45000;

    private static class Hopital {
        final String nomAgent;
        final double x;
        final double y;
        int nbLitsDispo;

        Hopital(String nomAgent, double x, double y, int nbLitsDispo) {
            this.nomAgent = nomAgent;
            this.x = x;
            this.y = y;
            this.nbLitsDispo = nbLitsDispo;
        }
    }

    private final List<Hopital> listeHopitaux = new ArrayList<>();

    @Override
    protected void setup() {
        listeHopitaux.add(new Hopital("Hopital_Nord", 15.0, 85.0, 3));
        listeHopitaux.add(new Hopital("Hopital_Centre", 50.0, 50.0, 2));
        listeHopitaux.add(new Hopital("Hopital_Sud", 85.0, 15.0, 2));

        inscrireService(this, SERVICE_COORD_SOINS);
        System.out.printf("[%s] Coordinateur médical actif avec %d hôpitaux (%d lits).%n",
            getLocalName(), listeHopitaux.size(), compterLits());

        addBehaviour(new CyclicBehaviour(this) {
            @Override
            public void action() {
                ACLMessage message_recu = receive();
                if (message_recu == null) {
                    block();
                    return;
                }
                try {
                    if (message_recu.getPerformative() == ACLMessage.REQUEST) {
                        gererDemande(message_recu);
                    }
                } catch (RuntimeException e) {
                    System.err.printf("[%s] Message ignoré (%s) : %s%n", getLocalName(), e, message_recu.getContent());
                }
            }
        });
    }

    private void gererDemande(ACLMessage demande) {
        String[] morceaux = decouper(demande.getContent());
        if (morceaux.length < 4 || !CHEMIN_HOPITAL.equals(morceaux[0])) {
            return;
        }
        String idMission = morceaux[1];
        double ix = enReel(morceaux[2]);
        double iy = enReel(morceaux[3]);

        Hopital meilleure = null;
        double distMin = Double.MAX_VALUE;
        for (Hopital h : listeHopitaux) {
            if (h.nbLitsDispo > 0) {
                double delai = Math.hypot(h.x - ix, h.y - iy);
                if (delai < distMin) {
                    distMin = delai;
                    meilleure = h;
                }
            }
        }

        ACLMessage reponse = demande.createReply();
        if (meilleure != null) {
            meilleure.nbLitsDispo--;
            reponse.setPerformative(ACLMessage.INFORM);
            reponse.setContent(composer(HOPITAL, idMission, meilleure.nomAgent, meilleure.x, meilleure.y, meilleure.nbLitsDispo));
            send(reponse);
            System.out.printf("[%s] %s orienté vers %s (lits restants=%d, total=%d)%n",
                getLocalName(), idMission, meilleure.nomAgent, meilleure.nbLitsDispo, compterLits());
            journaliser(this, "HOSPITAL_ROUTING", trouverIncident(idMission), "mission=" + idMission
                + " hopital=" + meilleure.nomAgent + " lits_restants=" + meilleure.nbLitsDispo);

            final Hopital h = meilleure;
            addBehaviour(new WakerBehaviour(this, DUREE_SEJOUR_MS) {
                @Override
                protected void onWake() {
                    h.nbLitsDispo++;
                    System.out.printf("[%s] Lit libéré à %s (lits=%d)%n", getLocalName(), h.nomAgent, h.nbLitsDispo);
                }
            });

            if (compterLits() == 0) {
                signalerHopitalPlein(idMission); // saturation globale : on prévient le répartiteur
            }
        } else {
            reponse.setPerformative(ACLMessage.FAILURE);
            reponse.setContent(composer(PAS_DE_LIT, idMission));
            send(reponse);
            journaliser(this, "NO_BEDS", trouverIncident(idMission), "mission=" + idMission);
            signalerHopitalPlein(idMission);
        }
    }

    private int compterLits() {
        int t = 0;
        for (Hopital h : listeHopitaux) {
            t += h.nbLitsDispo;
        }
        return t;
    }

    private void signalerHopitalPlein(String idMission) {
        AID repartiteur = rechercherUn(this, SERVICE_REPARTITION);
        if (repartiteur == null) {
            return;
        }
        send(creerMessage(ACLMessage.INFORM, repartiteur, idMission, composer(HOPITAL_PLEIN, idMission)));
        System.out.printf("[%s] Alerte saturation globale envoyée (%s)%n", getLocalName(), idMission);
    }

    @Override
    protected void takeDown() {
        retirerService(this);
    }
}
