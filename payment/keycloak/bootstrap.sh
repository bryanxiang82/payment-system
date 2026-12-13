#!/bin/sh
set -eu

CONFIG=/tmp/kcadm.config
KCADM=/opt/keycloak/bin/kcadm.sh

until "$KCADM" config credentials --config "$CONFIG" \
  --server http://keycloak:8080 \
  --realm master \
  --user "$KC_BOOTSTRAP_ADMIN_USERNAME" \
  --password "$KC_BOOTSTRAP_ADMIN_PASSWORD" >/dev/null 2>&1; do
  sleep 2
done

ensure_role() {
  if ! "$KCADM" get "roles/$1" --config "$CONFIG" -r payment >/dev/null 2>&1; then
    "$KCADM" create roles --config "$CONFIG" -r payment -s "name=$1" >/dev/null
  fi
}

user_id() {
  "$KCADM" get users --config "$CONFIG" -r payment -q "username=$1" --fields id \
    | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p'
}

ensure_user() {
  username=$1
  email=$2
  first_name=$3
  last_name=$4
  password=$5
  role=$6
  id=$(user_id "$username")
  if [ -z "$id" ]; then
    "$KCADM" create users --config "$CONFIG" -r payment \
      -s "username=$username" -s "email=$email" -s "firstName=$first_name" -s "lastName=$last_name" \
      -s "emailVerified=true" -s "enabled=true" >/dev/null
    "$KCADM" set-password --config "$CONFIG" -r payment --username "$username" --new-password "$password"
  else
    "$KCADM" update "users/$id" --config "$CONFIG" -r payment \
      -s "email=$email" -s "firstName=$first_name" -s "lastName=$last_name" \
      -s "emailVerified=true" -s "enabled=true" >/dev/null
  fi
  "$KCADM" add-roles --config "$CONFIG" -r payment --uusername "$username" --rolename "$role" >/dev/null
}

browser_client_id() {
  "$KCADM" get clients --config "$CONFIG" -r payment -q clientId=payment-browser --fields id \
    | sed -n 's/.*"id" : "\([^"]*\)".*/\1/p'
}

ensure_mapper() {
  client_id=$1
  mapper_name=$2
  mapper_json=$3
  if ! "$KCADM" get "clients/$client_id/protocol-mappers/models" --config "$CONFIG" -r payment \
    | grep -q "\"name\" : \"$mapper_name\""; then
    printf '%s' "$mapper_json" \
      | "$KCADM" create "clients/$client_id/protocol-mappers/models" --config "$CONFIG" -r payment -f - >/dev/null
  fi
}

ensure_role USER
ensure_role PAYMENT_ADMIN
ensure_user alice alice@example.test Alice Payment "$ALICE_PASSWORD" USER
ensure_user bob bob@example.test Bob Payment "$BOB_PASSWORD" USER
ensure_user payment-admin payment-admin@example.test Payment Administrator "$PAYMENT_ADMIN_PASSWORD" PAYMENT_ADMIN

client_id=$(browser_client_id)
test -n "$client_id"
"$KCADM" update "clients/$client_id" --config "$CONFIG" -r payment \
  -s 'redirectUris=["http://localhost:8080/login/oauth2/code/payment-browser","http://localhost:5173/login/oauth2/code/payment-browser"]' \
  -s 'webOrigins=["http://localhost:8080","http://localhost:5173"]' \
  -s 'attributes."post.logout.redirect.uris"="http://localhost:8080/*##http://localhost:5173/*"' >/dev/null
ensure_mapper "$client_id" preferred-username \
  '{"name":"preferred-username","protocol":"openid-connect","protocolMapper":"oidc-usermodel-property-mapper","consentRequired":false,"config":{"user.attribute":"username","claim.name":"preferred_username","jsonType.label":"String","access.token.claim":"true","id.token.claim":"true","userinfo.token.claim":"true","introspection.token.claim":"true"}}'
ensure_mapper "$client_id" realm-roles \
  '{"name":"realm-roles","protocol":"openid-connect","protocolMapper":"oidc-usermodel-realm-role-mapper","consentRequired":false,"config":{"claim.name":"realm_access.roles","jsonType.label":"String","multivalued":"true","access.token.claim":"true","id.token.claim":"true","userinfo.token.claim":"true","introspection.token.claim":"true"}}'

echo "Keycloak payment realm bootstrap completed."
