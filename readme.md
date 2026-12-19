# SRUU — Urban Emergency Response System (Multi-Agent System)

**SRUU** (*Système de Réponse aux Urgences Urbaines*) is a Multi-Agent System developed with **JADE** (Java Agent Development Framework) to simulate and coordinate urban emergency interventions on a 2D grid.

This project was built as part of the **Multi-Agent Systems** module at the *Higher Institute of Sciences (HIS)* — Master 2 in Data and Web Engineering.

---

## Overview

When an urban emergency occurs (medical emergency, fire, or building collapse), multiple specialized units must coordinate quickly and efficiently. SRUU models this environment using autonomous agents that communicate via **FIPA-ACL** messages and negotiate task allocations using the **Contract Net Protocol**.

### Key Features
- **Automatic Incident Detection:** Sensors monitor the city grid and trigger alerts with type, severity, and coordinates.
- **Dynamic Task Allocation:** Uses the **Contract Net Protocol** (`CFP`, `PROPOSE`, `ACCEPT_PROPOSAL`, `REJECT_PROPOSAL`, `REFUSE`) and a multi-criteria utility function.
- **No Shared Global State:** All coordination (including unit coordinates and statuses) is handled strictly through ACL messages using a shared vocabulary (`EmergencyOntology`).
- **Conflict Resolution & Robustness:**
  - Logical locking via FSM state reservation (`PROPOSED / RESERVED`) to prevent double-booking.
  - Timeouts on negotiations and reservations to prevent deadlocks.
  - Waiting queues with periodic retries when no suitable unit is available.
  - Dynamic task reassignment upon mission abort (e.g., firefighters running out of water).
- **Emergency Corridors & Medical Routing:** Traffic control opens temporary fast-track corridors, while a medical coordinator routes ambulances based on hospital bed availability.
- **Logging & Metrics:** Full event auditing and performance statistics generation (`sruu_log.txt` and `sruu_rapport.txt`).

---

## System Architecture

The system relies on **8 specialized agent classes**:

| Agent | Role |
| :--- | :--- |
| `SensorAgent` | Detects and reports incidents to the dispatcher. |
| `DispatcherAgent` | Central coordinator: decomposes incidents into missions, runs Contract Net, evaluates utility scores, and handles reassignments. |
| `AmbulanceAgent` | Handles `MEDICAL` missions and requests hospital routing. |
| `PompiersAgent` | Handles `FIRE` and `RESCUE` missions with limited water resources. |
| `PoliceAgent` | Handles `PERIMETER` and crowd control missions. |
| `CoordinateurAgent` | Manages hospital bed availability and directs ambulances. |
| `TraficAgent` | Opens temporary emergency corridors for faster travel. |
| `LoggerAgent` | Records system events and generates simulation metrics. |

---

## Utility Function

The `DispatcherAgent` evaluates incoming proposals using the following utility score:

$$U = 10m - 3\frac{d}{141} - 4\left(1 + \frac{g - 1}{4}\right)\min\left(\frac{\eta}{30}, 1\right) - 2w$$

Where:
- $m \in [0, 1]$: Unit-mission compatibility
- $d$: Distance between the unit and the incident (normalized by $141$)
- $\eta$: Estimated time of arrival (in ticks)
- $g \in [1, 5]$: Incident severity
- $w \in [0, 1]$: Recent workload of the unit

---

## Simulation Results

During evaluation, the system achieved:
- **11 / 11** incidents resolved
- **2.11 s** average response time
- **7.67 s** average resolution time

---

## Project Structure

```text
MiniProjet/
├── lib/
│   └── jade.jar
├── src/projet/
│   ├── AmbulanceAgent.java
│   ├── CoordinateurAgent.java
│   ├── DispatcherAgent.java
│   ├── EmergencyOntology.java
│   ├── Lanceur.java
│   ├── LoggerAgent.java
│   ├── PoliceAgent.java
│   ├── PompiersAgent.java
│   ├── SensorAgent.java
│   └── TraficAgent.java
└── bin/
```

---

## Getting Started

### Prerequisites
- Java JDK 8 or higher
- JADE (`lib/jade.jar` included in the project)

### Compile & Run
```bash
# Compile
javac -cp lib/jade.jar -d bin src/projet/*.java

# Run
java -cp "bin:lib/jade.jar" projet.Lanceur
```
*(On Windows, replace `:` with `;` in the classpath.)*

---

## Authors
- **KHIRAT Selma**
- **BOUDIAF Abderezak**

---

## Future Improvements
- Integrate an A* pathfinding algorithm accounting for real-time obstacles and traffic.
- Deploy agents across multiple distributed JADE containers.
- Add a real-time graphical user interface (GUI) to visualize agent movements on the city grid.