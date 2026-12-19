package projet;

import static projet.EmergencyOntology.*;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.CyclicBehaviour;
import jade.core.behaviours.WakerBehaviour;
import jade.lang.acl.ACLMessage;
import java.util.List;

/**
 * Agent Contrôleur de trafic (service DF : TRAFFIC).
 * Reçoit REQUEST OUVRIR_PASSAGE|mission|x|y du Répartiteur, diffuse à toutes les unités
 * INFORM PASSAGE_OUVERT|mission|x|y|timeout ; l'unité concernée roule 1,5x plus vite.
 * À l'expiration (WakerBehaviour), diffuse PASSAGE_EXPIRE|mission.
 */
public class TraficAgent extends Agent {

    private static final long DELAI_PASSAGE_MS = 6000;

    @Override
    protected void setup() {
        inscrireService(this, SERVICE_CIRCULATION);
        System.out.printf("[%s] Contrôleur de trafic actif.%n", getLocalName());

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
                        libererPassage(message_recu);
                    }
                } catch (RuntimeException e) {
                    System.err.printf("[%s] Message ignoré (%s) : %s%n", getLocalName(), e, message_recu.getContent());
                }
            }
        });
    }

    private void libererPassage(ACLMessage demande) {
        String[] morceaux = decouper(demande.getContent());
        if (morceaux.length < 4 || !OUVRIR_PASSAGE.equals(morceaux[0])) {
            return;
        }
        String idMission = morceaux[1];
        String versX = morceaux[2];
        String versY = morceaux[3];

        envoyerATous(idMission, composer(PASSAGE_OUVERT, idMission, versX, versY, DELAI_PASSAGE_MS));
        System.out.printf("[%s] Corridor ouvert pour %s vers (%s, %s) (timeout=%d ms)%n",
            getLocalName(), idMission, versX, versY, DELAI_PASSAGE_MS);
        journaliser(this, "CORRIDOR_OPEN", trouverIncident(idMission), "mission=" + idMission + " timeout_ms=" + DELAI_PASSAGE_MS);

        addBehaviour(new WakerBehaviour(this, DELAI_PASSAGE_MS) {
            @Override
            protected void onWake() {
                envoyerATous(idMission, composer(PASSAGE_EXPIRE, idMission));
                System.out.printf("[%s] Corridor expiré pour %s%n", getLocalName(), idMission);
            }
        });
    }

    private void envoyerATous(String idMission, String corps) {
        List<AID> listeVehicules = rechercher(this, SERVICES_TERRAIN);
        if (listeVehicules.isEmpty()) {
            return;
        }
        ACLMessage message_recu = creerMessage(ACLMessage.INFORM, null, idMission, corps);
        for (AID vehiculeCourant : listeVehicules) {
            message_recu.addReceiver(vehiculeCourant);
        }
        send(message_recu);
    }

    @Override
    protected void takeDown() {
        retirerService(this);
    }
}
