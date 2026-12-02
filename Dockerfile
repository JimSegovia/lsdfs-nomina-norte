FROM node:22-bookworm-slim AS frontend
WORKDIR /build
COPY package.json package-lock.json ./
RUN npm ci
COPY demo ./demo
COPY app/cloud/search-schema.js ./app/cloud/search-schema.js
RUN npm run build:web

FROM eclipse-temurin:17-jdk AS build
WORKDIR /app
COPY src ./src
RUN javac --release 17 -encoding UTF-8 -d out src/lsdfs/*.java \
    && java -cp out lsdfs.Generador datos/conjunto todas 100 42 0.1

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/out ./out
COPY --from=build /app/datos/conjunto ./datos/conjunto
COPY --from=frontend /build/demo/index.html /build/demo/style.css /build/demo/search.bundle.js ./demo/
RUN mkdir -p datos/salidas-web resultados && chown -R 1000:1000 /app
USER 1000:1000
ENV HOST=0.0.0.0
EXPOSE 10000
CMD ["java", "-cp", "out", "lsdfs.ServidorWeb"]
