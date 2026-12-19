package projet;

import jade.core.Profile;
import jade.core.ProfileImpl;
import jade.core.Runtime;
import jade.wrapper.AgentContainer;
import jade.wrapper.AgentController;
import jade.wrapper.StaleProxyException;
import java.util.Timer;
import java.util.TimerTask;

/**
 * Lanceur des scénarios :
 *
 * Usage : java projet.Lanceur <scenario> [duree_s] [nogui]
 *   scenario 1 : deux incidents simultanés (FIRE + MEDICAL)
 *   scenario 2 : conflit de ressources -> abandon d'un camion (citerne vide) + réaffectation,
 *                et deux urgences médicales pour une seule ambulance (file d'attente)
 *   scenario 3 : simulation continue avec incidents aléatoires -> rapport du Logger
 *   duree_s    : arrêt automatique après N secondes (0 = jamais, fermer la GUI JADE pour arrêter)
 *
 * Les noms donnés ici ne servent qu'à créer les agents : aucun agent ne les utilise
 * pour communiquer (tout passe par les pages jaunes du DF).
 */
public class Lanceur {

    public static void main(String[] args) throws Exception {
        String listeScenario = args.length > 0 ? args[0] : "1";
        int dureeTotale = args.length > 1 ? Integer.parseInt(args[1]) : 0;
        boolean identifiant = !(args.length > 2 && "nogui".equalsIgnoreCase(args[2]));

        Runtime environnement = Runtime.instance();
        environnement.setCloseVM(true);
        Profile caracteristiques = new ProfileImpl();
        caracteristiques.setParameter(Profile.GUI, String.valueOf(identifiant));
        AgentContainer caractere = environnement.createMainContainer(caracteristiques);

        // Infrastructure (toujours présente)
        lancerAgent(caractere, "logger", LoggerAgent.class);
        lancerAgent(caractere, "dispatcher", DispatcherAgent.class);
        lancerAgent(caractere, "trafic", TraficAgent.class);
        lancerAgent(caractere, "coordMedical", CoordinateurAgent.class);

        switch (listeScenario) {
            case "2":
                System.out.println(">>> SCENARIO 2 : conflit de ressources et réaffectation");
                lancerAgent(caractere, "pompiers1", PompiersAgent.class, "50", "50");
                lancerAgent(caractere, "pompiers2", PompiersAgent.class, "90", "90");
                lancerAgent(caractere, "ambulance1", AmbulanceAgent.class, "20", "20");
                lancerAgent(caractere, "police1", PoliceAgent.class, "75", "25");
                // Feu très grave proche de pompiers1 : sa citerne se vide -> ABORT -> pompiers2 prend le relais
                lancerAgent(caractere, "capteurFeu", SensorAgent.class, "40", "60", "2000", "FIRE", "5", "1");
                // Deux urgences médicales quasi simultanées pour une seule ambulance
                lancerAgent(caractere, "capteurMed1", SensorAgent.class, "30", "30", "2500", "MEDICAL", "4", "1");
                lancerAgent(caractere, "capteurMed2", SensorAgent.class, "15", "40", "3000", "MEDICAL", "3", "1");
                break;
            case "3":
                System.out.println(">>> SCENARIO 3 : simulation continue + rapport du Logger");
                lancerAgent(caractere, "ambulance1", AmbulanceAgent.class, "20", "20");
                lancerAgent(caractere, "ambulance2", AmbulanceAgent.class, "80", "80");
                lancerAgent(caractere, "pompiers1", PompiersAgent.class, "50", "50");
                lancerAgent(caractere, "pompiers2", PompiersAgent.class, "85", "20");
                lancerAgent(caractere, "police1", PoliceAgent.class, "75", "25");
                lancerAgent(caractere, "police2", PoliceAgent.class, "25", "75");
                lancerAgent(caractere, "capteurA", SensorAgent.class, "30", "40", "10000");
                lancerAgent(caractere, "capteurB", SensorAgent.class, "70", "65", "13000");
                lancerAgent(caractere, "capteurC", SensorAgent.class, "55", "20", "17000");
                break;
            case "1":
            default:
                System.out.println(">>> SCENARIO 1 : deux incidents simultanés (FIRE + MEDICAL)");
                lancerAgent(caractere, "ambulance1", AmbulanceAgent.class, "20", "20");
                lancerAgent(caractere, "pompiers1", PompiersAgent.class, "50", "50");
                lancerAgent(caractere, "police1", PoliceAgent.class, "75", "25");
                lancerAgent(caractere, "capteurFeu", SensorAgent.class, "30", "70", "3000", "FIRE", "2", "1");
                lancerAgent(caractere, "capteurMed", SensorAgent.class, "70", "30", "3000", "MEDICAL", "3", "1");
                break;
        }

        if (dureeTotale > 0) {
            // Arrêt programmé de la plateforme (hors agents) : le Logger écrit son rapport final
            new Timer(true).schedule(new TimerTask() {
                @Override
                public void run() {
                    System.out.println(">>> Fin de la simulation (" + dureeTotale + " s)");
                    try {
                        caractere.getAgent("logger").kill(); // le Logger écrit le rapport final en premier
                    } catch (Exception e) {
                        // déjà arrêté
                    }
                    try {
                        caractere.kill();
                    } catch (StaleProxyException e) {
                        System.exit(0);
                    }
                }
            }, dureeTotale * 1000);
        }
    }

    private static void lancerAgent(AgentContainer caractere, String nomAgent, Class<?> nomClasse, Object... args)
            throws StaleProxyException {
        AgentController a = caractere.createNewAgent(nomAgent, nomClasse.getName(), args);
        a.start();
    }
}
