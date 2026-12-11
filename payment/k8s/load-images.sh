#!/bin/sh
set -eu

cluster_node=payment-control-plane
images="
redis:7-alpine
postgres:16-alpine
apache/kafka:3.9.1
nacos/nacos-server:v3.1.1
prom/prometheus:v3.16.0
grafana/grafana-oss:13.0.2
quay.io/keycloak/keycloak:26.8.1
payment-payment:latest
payment-notification:latest
payment-gateway:latest
"

for image in $images; do
  echo "LOADING $image"
  docker save "$image" | docker exec -i "$cluster_node" ctr --namespace=k8s.io images import -
done
