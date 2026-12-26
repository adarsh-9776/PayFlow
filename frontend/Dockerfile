FROM node:24.16.0-alpine AS build
WORKDIR /app
COPY package.json package-lock.json ./
RUN --mount=type=cache,target=/root/.npm npm ci --no-audit --no-fund
COPY index.html vite.config.js ./
COPY public ./public
COPY src ./src
RUN npm run build

FROM nginx:1.30.1-alpine
# Kubernetes provides a stable ClusterIP. Compose mounts a DNS-aware upstream instead.
RUN echo 'server payment-service:8081;' > /etc/nginx/payment-upstream.conf
COPY nginx.conf /etc/nginx/nginx.conf
COPY --from=build /app/dist/ /srv/payflow/
USER 101:101
EXPOSE 8080
STOPSIGNAL SIGQUIT
HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
  CMD wget -q -O /dev/null http://127.0.0.1:8080/healthz || exit 1
ENTRYPOINT ["nginx", "-g", "daemon off;"]
