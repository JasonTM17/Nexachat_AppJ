FROM nginxinc/nginx-unprivileged:1.27-alpine AS assets
USER root
COPY site/ /stage/
RUN rm -f \
    /stage/vercel.json \
    /stage/check.py \
    /stage/.gitignore \
    /stage/.vercelignore \
    /stage/README.md

FROM nginxinc/nginx-unprivileged:1.27-alpine

COPY deploy/docker/nginx-web.conf /etc/nginx/conf.d/default.conf
COPY --from=assets --chown=101:101 /stage/ /usr/share/nginx/html/

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=3s --start-period=5s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/healthz || exit 1
