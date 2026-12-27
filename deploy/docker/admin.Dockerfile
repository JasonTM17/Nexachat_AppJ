FROM node:22-bookworm-slim AS build
WORKDIR /src

COPY admin-web/package.json admin-web/package-lock.json ./admin-web/
RUN cd admin-web && npm ci

COPY site/assets/fonts ./site/assets/fonts
COPY admin-web ./admin-web

ARG VITE_API_URL=https://api.nexachat.io.vn
ENV VITE_API_URL=${VITE_API_URL}

RUN cd admin-web && npx tsc -b --noEmit && npx vite build --base=/admin/ --outDir dist-deploy

FROM nginxinc/nginx-unprivileged:1.27-alpine

COPY deploy/docker/nginx-admin.conf /etc/nginx/conf.d/default.conf
COPY --from=build --chown=101:101 /src/admin-web/dist-deploy /usr/share/nginx/html/admin

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1
