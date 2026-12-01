FROM node:22-bookworm-slim

WORKDIR /app
RUN apt-get update \
    && apt-get install -y --no-install-recommends openjdk-17-jdk-headless \
    && rm -rf /var/lib/apt/lists/*

COPY package.json package-lock.json ./
RUN npm ci
COPY . .
RUN npm run build:web \
    && javac --release 17 -encoding UTF-8 -d out src/lsdfs/*.java \
    && java -cp out lsdfs.Generador datos/conjunto todas 100 42 0.1 \
    && mkdir -p datos/salidas-web resultados \
    && npm prune --omit=dev \
    && chown -R node:node /app

USER node
ENV HOST=0.0.0.0
EXPOSE 10000
CMD ["node", "app/cloud/server.js"]
