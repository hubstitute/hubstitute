#!/usr/bin/env bash
# hubstitute with executor-act on a local kind (or k3d: DISTRIBUTION=k3d) cluster (DESIGN.md §11).
# See README.md here.
#
# Creates the cluster, loads the image, installs the chart, deploys a "greeter" service in another
# namespace, seeds a repository whose workflow calls it by its cluster DNS name, runs the workflow
# and waits for it. Needs kind or k3d, kubectl, helm, git, curl, jq, and docker or podman; run
# `mvn package` first.
set -euo pipefail

DISTRIBUTION=${DISTRIBUTION:-kind}
CLUSTER=${CLUSTER:-hubstitute}
NAMESPACE=${NAMESPACE:-hubstitute}
ENGINE=${ENGINE:-$(command -v docker >/dev/null && echo docker || echo podman)}
JOB_IMAGE=${JOB_IMAGE:-docker.io/library/node:24-alpine3.23}
ROOT=$(cd "$(dirname "$0")/../.." && pwd)
WORK=$(mktemp -d)
PIDS=()
cleanup() {
  for pid in "${PIDS[@]}"; do kill "$pid" 2>/dev/null || true; done
  rm -rf "$WORK"
}
trap cleanup EXIT

step() { printf '\n==> %s\n' "$*"; }

if [ "$ENGINE" = podman ]; then export KIND_EXPERIMENTAL_PROVIDER=podman; fi

step "Cluster $CLUSTER ($DISTRIBUTION)"
# A kubeconfig of its own: your current context and kubeconfig stay as they are.
export KUBECONFIG="$WORK/kubeconfig"
case "$DISTRIBUTION" in
  kind)
    kind get clusters 2>/dev/null | grep -qx "$CLUSTER" || kind create cluster --name "$CLUSTER"
    kind export kubeconfig --name "$CLUSTER" ;;
  k3d)
    k3d cluster list "$CLUSTER" >/dev/null 2>&1 \
      || k3d cluster create "$CLUSTER" --wait --kubeconfig-update-default=false
    k3d kubeconfig get "$CLUSTER" > "$KUBECONFIG" ;;
  *) echo "DISTRIBUTION must be kind or k3d" >&2; exit 64 ;;
esac

step "Image"
"$ENGINE" build -t localhost/hubstitute:dev "$ROOT/hubstitute-server"
"$ENGINE" save -o "$WORK/image.tar" localhost/hubstitute:dev
if [ "$DISTRIBUTION" = kind ]; then
  kind load image-archive "$WORK/image.tar" --name "$CLUSTER"
else
  k3d image import "$WORK/image.tar" --cluster "$CLUSTER"
fi

step "Chart"
helm upgrade --install hubstitute "$ROOT/deploy/helm/hubstitute" \
  --namespace "$NAMESPACE" --create-namespace \
  --set image.repository=localhost/hubstitute --set image.tag=dev --set image.pullPolicy=Never \
  --set-string "act.platforms.ubuntu-latest=$JOB_IMAGE" \
  --wait --timeout 10m

step "A service in another namespace: greeter.backend"
kubectl create namespace backend --dry-run=client -o yaml | kubectl apply -f -
kubectl -n backend apply -f - <<YAML
apiVersion: apps/v1
kind: Deployment
metadata: {name: greeter}
spec:
  selector: {matchLabels: {app: greeter}}
  template:
    metadata: {labels: {app: greeter}}
    spec:
      containers:
        - name: greeter
          image: $JOB_IMAGE
          command: [node, -e, "require('http').createServer((q, r) => r.end('hello from the cluster')).listen(8080)"]
          ports: [{containerPort: 8080}]
---
apiVersion: v1
kind: Service
metadata: {name: greeter}
spec:
  selector: {app: greeter}
  ports: [{port: 8080}]
YAML
kubectl -n backend rollout status deployment/greeter --timeout 5m

step "Port-forwards: hubstitute on localhost:8080, the OIDC provider on localhost:8081"
kubectl -n "$NAMESPACE" port-forward svc/hubstitute-hubstitute 8080:8080 >/dev/null &
PIDS+=($!)
kubectl -n "$NAMESPACE" port-forward svc/hubstitute-hubstitute-oidc 8081:8080 >/dev/null &
PIDS+=($!)
for _ in $(seq 60); do
  curl -sf localhost:8080/_hubstitute/health >/dev/null && curl -s localhost:8081 >/dev/null && break
  sleep 1
done

step "Seeding: user ci-bot, organisation octo-org, repository example-repo with a workflow"
API=localhost:8080
ADMIN=$(curl -sf localhost:8081/default/token -d grant_type=client_credentials \
          -d client_id=admin -d client_secret=x | jq -r .access_token)
auth=(-H "Authorization: Bearer $ADMIN")
curl -s "${auth[@]}" $API/admin/users -d '{"login": "ci-bot"}' >/dev/null
curl -s "${auth[@]}" $API/admin/organizations -d '{"login": "octo-org", "admin": "ci-bot"}' >/dev/null
PAT=$(curl -sf "${auth[@]}" $API/admin/users/ci-bot/authorizations -d '{"scopes": ["repo"]}' \
        | jq -r .token)
pat=(-H "Authorization: token $PAT")
curl -s "${pat[@]}" $API/orgs/octo-org/repos -d '{"name": "example-repo"}' >/dev/null

git init -q -b main "$WORK/repo"
mkdir -p "$WORK/repo/.github/workflows"
cat > "$WORK/repo/.github/workflows/ci.yml" <<'YAML'
name: CI
on: workflow_dispatch
jobs:
  call:
    runs-on: ubuntu-latest
    steps:
      - name: Call a service in another namespace
        shell: sh
        run: |
          wget -q -O - http://greeter.backend.svc.cluster.local:8080/
          wget -q -O - http://greeter.backend:8080/ | grep 'hello from the cluster'
      - name: Call hubstitute
        shell: sh
        env:
          TOKEN: ${{ github.token }}
        run: |
          wget -q -O - --header "Authorization: Bearer $TOKEN" \
            "$GITHUB_API_URL/repos/$GITHUB_REPOSITORY" | grep -q '"name":"example-repo"'
YAML
git -C "$WORK/repo" add -A
git -C "$WORK/repo" -c user.name=ci-bot -c user.email=ci-bot@example.com commit -qm CI
git -C "$WORK/repo" push -q "http://ci-bot:$PAT@$API/octo-org/example-repo.git" main

step "Running the workflow"
curl -sf "${pat[@]}" $API/repos/octo-org/example-repo/actions/workflows/ci.yml/dispatches \
  -d '{"ref": "main"}' >/dev/null
for _ in $(seq 300); do
  RUN=$(curl -sf "${pat[@]}" $API/repos/octo-org/example-repo/actions/runs | jq '.workflow_runs[0]')
  [ "$(jq -r .status <<<"$RUN")" = completed ] && break
  sleep 2
done
CONCLUSION=$(jq -r .conclusion <<<"$RUN")
echo "Run $(jq -r .id <<<"$RUN"): $CONCLUSION"
if [ "$CONCLUSION" != success ]; then
  JOB=$(curl -sf "${pat[@]}" "$API/repos/octo-org/example-repo/actions/runs/$(jq -r .id <<<"$RUN")/jobs" \
          | jq -r '.jobs[0].id')
  # The log's URL is built from the external URL (in-cluster): fetch its path from here.
  LOG=$(curl -s -o /dev/null -w '%{redirect_url}' "${pat[@]}" \
          "$API/repos/octo-org/example-repo/actions/jobs/$JOB/logs")
  curl -s "$API/${LOG#*://*/}" || true
  exit 1
fi
if [ "$DISTRIBUTION" = kind ]; then
  echo "Done. Delete the cluster with: kind delete cluster --name $CLUSTER"
else
  echo "Done. Delete the cluster with: k3d cluster delete $CLUSTER"
fi
