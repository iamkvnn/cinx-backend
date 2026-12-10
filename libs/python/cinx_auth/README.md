# cinx-auth

The access-token rules the Python services share: token type, user and service claims, MFA step-up, and the decode
against auth's JWKS. `assistant` and `recommendation` install it by path (the `../libs/python/cinx_auth` line in their
`requirements.txt`, read from the service directory), so their images build from the repository root.

Change a rule here and both services follow. The Java side of the same rules is `common/security`.
