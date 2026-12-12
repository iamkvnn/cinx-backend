# @cinx/service-token

The client-credentials token a Node service calls other services' `/internal/**` APIs with. `campus` and `runner`
depend on it by path (`file:../libs/node/service-token`), so their images build from the repository root.
auth issues a token for one target service (`audience`), so a caller of several services keeps one per target.
