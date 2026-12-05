# 598 the-edge-moves-side-by-side-behind-region-flags
epic: none · pr: none

## Decisions
- @edge @cutover — The edge moves from the hostNetwork Traefik and cloudflared on the dedicated ingress node to an upstream-chart Traefik (`traefik-edge`, a DaemonSet on `role=data` behind a ClusterIP Service) and a pod-network `cloudflared-edge`, side by side, with each region's step chosen by `edge.origin` (`localhost` or `service`) and `edge.legacy` (whether the old pair still renders). The old Traefik listens on the host's port 443, while the chart's serves a ClusterIP Service, and the tunnel's origin is one value for the whole tunnel, so a connector on the pod network that joins before the origin moves forwards to a loopback where nothing listens; the order is new Traefik, origin switch, new connector, then the old pair goes. Re-check [manual]: the cloudflare stack's tunnel configuration names one `originService` per region, not per connector.
  REJECTED: moving the hostNetwork Traefik in place — it changes the node and the network mode in one step, and the only way back is another full rollout of the region's entry.
  INVARIANT: `edge.legacy: false` only with `edge.origin: service`, and `networkPolicy.enabled` and `pss.enforce` each only with `edge.legacy: false` — enforced by the chart's values schema and the deploy-test chart refusals.
  NON-GOAL: the app nodes — the data node holds the edge for now because the app nodes lack the memory; spreading it to every node stays the end state of the edge-on-every-node decision.
- @edge @origin — cloudflared-edge reaches traefik-edge by the Service's DNS name, `traefik-edge.danteplanner.svc.cluster.local`, not by a fixed address. A ClusterIP is assigned when the Service is created, so a fixed one is a second value the Service and the tunnel configuration must agree on, and a re-created Service gets another.
  REJECTED: pinning the Service's `clusterIP` and naming it as the origin — the address is then held in two stacks, and a collision with an address already assigned fails the Service's creation.
- @edge @eviction — Under memory pressure on the data node the edge is evicted before the data workloads. traefik-edge and cloudflared-edge run in the PriorityClass `edge` (value -100, below the default 0, preemption Never), and the kubelet's node-pressure eviction ranks pods using more than their request first and then by priority; the auth Redis, the rate-limit Redis and Prometheus keep state that a restart loses or rebuilds, while the edge restarts without state.
  REJECTED: a priority above the data workloads — the kubelet would then evict a Redis or Prometheus to keep a proxy that restarts in seconds.
  INVARIANT: the PriorityClass `edge` stays below the priority of every data workload — unenforced.
  NON-GOAL: the kernel OOM killer — it ignores priority and kills the container furthest over its request.
- @edge @versions — The upstream Traefik chart version is the pin for the Traefik image, the same as every other upstream-chart component; no digest is set on the chart's image. A digest beside the chart version would let a chart raise leave the image behind, or the reverse.
  REJECTED: a digest in the chart values, as the hand-written images carry — the chart's appVersion and the digest would then be two pins Renovate moves separately.
- @edge @network-policy — The app namespace gets an ingress-only default deny once a region's legacy edge is gone, and Prometheus reaches the backend on its serving port 8080, where the annotation-driven scrape already reads. The public route already refuses `/actuator`, and the readiness route, the probes and Traefik all use 8080, so a second management port would still need Traefik's allow on it.
  REJECTED: moving actuator to a management port — the probes, the health route and the Service change too, and a reader-first two-step deploy is needed for the scrape, for no reduction in who reaches the backend.
  REJECTED: egress rules in the first step — DNS, the API server and the database all leave the namespace, and an ingress deny already closes the paths between pods.
  INVARIANT: every pod rendered into the namespace is admitted by an allow or listed as receiving no ingress — enforced by the deploy-test rendered NetworkPolicy check.

## Takeaway
- takeaway: when a value applies to every instance at once (a tunnel's origin), add the new instances only after the value moves, and keep the old ones until the new ones serve.
