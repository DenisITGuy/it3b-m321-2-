import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

// Einstellungen für Vite, das Werkzeug, das die React-App baut und im Entwicklungsmodus startet.
export default defineConfig({
  // Das Plugin bringt Vite bei, JSX (HTML-ähnliche Schreibweise in JavaScript) zu übersetzen.
  plugins: [react()],
  server: {
    // Im Entwicklungsmodus (npm run dev) läuft die App auf einem eigenen Port.
    // Damit "/api/..." trotzdem beim chat-service ankommt, reicht Vite diese Aufrufe an den
    // Gateway auf localhost:8080 weiter. Im Docker-Stack macht das nginx selbst.
    proxy: {
      "/api": "http://localhost:8080",
    },
  },
});
