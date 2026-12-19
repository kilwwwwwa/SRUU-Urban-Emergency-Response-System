package projet;

import static projet.EmergencyOntology.*;

import jade.core.AID;
import jade.core.Agent;
import jade.core.behaviours.TickerBehaviour;
import jade.lang.acl.ACLMessage;
import java.util.Random;
import java.util.UUID;

/**
 * Agent Capteur : point d'entrée des incidents.
 *
 * Arguments (tous optionnels) :
 *   x  y  periode_ms  type  gravite  nombre
 *   - type    : FIRE | MEDICAL | EFFONDREMENT | RANDOM (défaut RANDOM)
 *   - gravite : 1..5, ou 0 = aléatoire (défaut 0)
 *   - nombre  : nombre d'alertes à émettre, 0 = illimité (défaut 0)
 *
 * Exemple : capteur1:projet.SensorAgent(30,40,8000,FIRE,5,1)
 */
public class SensorAgent extends Agent {

    private double x;
    private double y;
    private long intervalle = 8000;
    private String typeImpose = null;   // null = aléatoire
    private int graviteImposee = 0;      // 0 = aléatoire
    private int limiteNombre = 0;        // 0 = illimité
    private int nbEnvoyes = 0;
    private final Random hasard = new Random();

    @Override
    protected void setup() {
        Object[] args = getArguments();
        // coordonnées fixes : lieu surveillé par le capteur
        if (args != null && args.length >= 2) {
            this.x = enReel(args[0].toString());
            this.y = enReel(args[1].toString());
        } else {
            this.x = 10 + hasard.nextInt(81);
            this.y = 10 + hasard.nextInt(81);
        }
        if (args != null && args.length >= 3) {
            this.intervalle = Long.parseLong(args[2].toString().trim());
        }
        if (args != null && args.length >= 4) {
            String t = args[3].toString().trim().toUpperCase();
            this.typeImpose = "RANDOM".equals(t) ? null : t;
        }
        if (args != null && args.length >= 5) {
            this.graviteImposee = Integer.parseInt(args[4].toString().trim());
        }
        if (args != null && args.length >= 6) {
            this.limiteNombre = Integer.parseInt(args[5].toString().trim());
        }

        inscrireService(this, SERVICE_CAPTEUR);
        System.out.printf("[%s] Capteur actif en (%s, %s), période=%d ms, type=%s%n",
            getLocalName(), formater(x), formater(y), intervalle, typeImpose == null ? "RANDOM" : typeImpose);

        // Génération périodique d'incidents (TickerBehaviour : pas de Thread.sleep)
        addBehaviour(new TickerBehaviour(this, intervalle) {
            @Override
            protected void onTick() {
                if (limiteNombre > 0 && nbEnvoyes >= limiteNombre) {
                    stop();
                    return;
                }
                creerAlerte();
                if (limiteNombre > 0 && nbEnvoyes >= limiteNombre) {
                    stop();
                }
            }
        });
    }

    private void creerAlerte() {
        String categorie = typeImpose != null ? typeImpose : TYPES_INCIDENT[hasard.nextInt(TYPES_INCIDENT.length)];
        int niveauGravite = graviteImposee > 0 ? graviteImposee : 1 + hasard.nextInt(5);
        String idIncident = "INC-" + UUID.randomUUID().toString().substring(0, 6);

        // Recherche du répartiteur dans les pages jaunes
        AID repartiteur = rechercherUn(this, SERVICE_REPARTITION);
        if (repartiteur == null) {
            System.out.printf("[%s] Aucun répartiteur trouvé sur le DF, alerte reportée%n", getLocalName());
            return;
        }

        // INFORM : ALERT|idIncident|type|gravite|x|y
        String corps = composer(ALERTE, idIncident, categorie, niveauGravite, x, y);
        send(creerMessage(ACLMessage.INFORM, repartiteur, idIncident, corps));
        nbEnvoyes++;
        System.out.printf("[%s] Alerte envoyée -> %s%n", getLocalName(), corps);
    }

    @Override
    protected void takeDown() {
        retirerService(this);
        System.out.printf("[%s] Arrêt du capteur.%n", getLocalName());
    }
}
