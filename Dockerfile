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
RUN javac --release 17 -encoding UTF-8 -d out src/lsdfs/*.java

FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/out ./out
COPY dataset ./dataset
COPY --from=frontend /build/demo/index.html /build/demo/style.css /build/demo/search.bundle.js ./demo/
RUN mkdir -p datos/salidas-web resultados && chown -R 1000:1000 /app
ARG TOTAL_DOCUMENTOS=1000000
RUN java -cp out lsdfs.EscalaDocumentos /app/documentos "$TOTAL_DOCUMENTOS" \
    && test "$(find /app/documentos -type f -name 'DOC-*.txt' | wc -l)" -eq "$TOTAL_DOCUMENTOS"
USER 1000:1000
ENV HOST=0.0.0.0
EXPOSE 10000
CMD ["java", "-cp", "out", "lsdfs.ServidorWeb"]
