# hubstitute on kind

`quickstart.sh` brings up hubstitute with executor-act on a local [kind](https://kind.sigs.k8s.io)
cluster, using the chart in `deploy/helm/hubstitute`, and proves that workflows can reach services
by their cluster DNS names:

```bash
mvn package -DskipTests
deploy/kind/quickstart.sh                     # CLUSTER=…, NAMESPACE=…, ENGINE=docker|podman
DISTRIBUTION=k3d deploy/kind/quickstart.sh    # the same on k3d
```

It:

1. creates the cluster (`hubstitute` by default), with a kubeconfig of its own, so your current
   context stays as it is;
2. builds the image and loads it into the cluster;
3. installs the chart: hubstitute, PostgreSQL and a development OIDC provider
   (mock-oauth2-server), with `executor=act` and a Docker-in-Docker sidecar;
4. deploys a `greeter` service in the `backend` namespace;
5. seeds the user `ci-bot`, the organisation `octo-org` and `octo-org/example-repo`, with a
   workflow that calls `greeter.backend.svc.cluster.local` (and `greeter.backend`, through the
   search domains) and hubstitute's API;
6. dispatches the workflow and waits for it to succeed.

It was tried on kind with rootless Podman. On the same machine, k3d's own k3s server didn't
start under rootless Podman, so the k3d path is untested there.

## How it fits together

- **The image** ships act (pinned, checked against its SHA-256) and the executors' jars.
  `HUBSTITUTE_EXECUTOR` picks one: `none` (runs stay queued) or `act`.
- **Jobs' container runtime:** a privileged `docker:dind` native sidecar (an init container with
  `restartPolicy: Always`, so Kubernetes 1.29 or later), listening on `127.0.0.1:2375` only.
  hubstitute's act points at it. Its `/var/lib/docker` is an `emptyDir`, or a PVC
  (`act.dind.storage.persistent`) so that pulled job images survive restarts.
- **Networking from jobs:** job containers run on the sidecar's host network, which is the pod's,
  so they reach what the pod reaches, and their loopback is the pod's. They reach hubstitute as
  `hubstitute.localhost` on loopback, at the external URL's port (by default the in-cluster
  service's, 8080, where hubstitute itself listens; for another, such as an ingress's 80, the
  executor forwards from loopback to the external URL), and act's artifact and cache servers in
  the pod. The daemon gives them the pod's DNS servers and search domains, so cluster names
  resolve without configuration. Where that's not enough, `act.dind.extraArgs` passes `dockerd` flags such as
  `--dns` or `--dns-search`.
- **Job images:** `act.platforms` maps `runs-on` labels, including self-hosted ones, to images.
  `act.registryCredentialsSecret` names a `kubernetes.io/dockerconfigjson` secret for private
  registries.
- **Storage and configuration:** a PVC for the data directory; PostgreSQL bundled or external
  (`database.*`); external URL, OIDC issuer and JWKS URI, admin role, ingress host, resources;
  probes on `/_hubstitute/health/liveness` and `/readiness`. See `values.yaml`.

## Seeding

The script's seeding step is a starting point. With the admin API and GitHub's own endpoints you
can also:

- push existing clones: `git push http://<user>:<token>@<host>/<owner>/<repo>.git --mirror`;
- mirror actions from github.com into an `actions` organisation (clone, then push their tags;
  leave out their `.github/workflows`, or pushing the mirror runs their CI), and
  create stand-in repositories for actions that would reach the outside world;
- set secrets (encrypted with the repository's public key, as on GitHub) and variables;
- create releases and upload their assets.

## Known limits

- The Docker-in-Docker sidecar must be privileged. Clusters that forbid privileged pods (Pod
  Security `restricted` or `baseline`), and some rootless container engines running kind, can't
  run it.
- One hubstitute instance per data directory: the deployment is `Recreate`, with one replica.
