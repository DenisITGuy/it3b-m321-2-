# Zweistufiger Build für den Gateway.
# Stufe 1 baut die React-App mit Node. Stufe 2 enthält nur nginx und das fertige Ergebnis,
# Node und node_modules landen nicht im Image, das am Ende läuft.

# --- Stufe 1: React-App bauen ---
FROM node:22-alpine AS build
WORKDIR /app
# Zuerst nur package.json und package-lock.json kopieren und installieren. Docker merkt sich diesen
# Schritt; solange sich die Abhängigkeiten nicht ändern, wird npm ci beim nächsten Build übersprungen.
COPY web-ui/package.json web-ui/package-lock.json ./
RUN npm ci
COPY web-ui/ ./
RUN npm run build

# --- Stufe 2: mit nginx ausliefern ---
FROM nginx:alpine
COPY gateway/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
