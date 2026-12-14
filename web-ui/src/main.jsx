import { createRoot } from "react-dom/client";
import App from "./App.jsx";
import "./style.css";

// Startpunkt der App: Wir suchen das leere Element aus index.html und lassen React dort
// die Komponente App anzeigen. Bewusst ohne <StrictMode>: Der würde im Entwicklungsmodus jeden
// useEffect doppelt ausführen, und man sähe pro Raum zwei Streams im Netzwerk-Tab.
const wurzelElement = document.getElementById("root");
const wurzel = createRoot(wurzelElement);
wurzel.render(<App />);
