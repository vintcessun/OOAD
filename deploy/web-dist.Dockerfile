# Both gateways get their TLS and routing templates from the Swarm stack.
FROM nginx:1.27-alpine
COPY . /usr/share/nginx/html
