# #434: client registration requires `refresh_token` and refuses public clients

Status: approved by the owner, 2026-12-31. Scope: `openespi-authserver` only.

## Why

- A customer grant lasts for the term the customer chose only through its refresh token (#415). #429 refuses a customer
  grant to a client without `refresh_token`, but only at the authorization request, so a Third Party learns of it late.
- ESPI supports neither public clients nor PKCE (REQ.21 v4.1). The admin client API accepts public clients, and its
  `require_proof_key` can make PKCE mandatory for a client with a secret, which locks out a Third Party that follows ESPI.
- ESPI's own schema agrees: `ApplicationInformation.grant_types` has `minOccurs="2"` (`espi.xsd`).

## Rules

1. **`authorization_code` requires `refresh_token`**, for RFC 7591 self-registration and for the admin API's create. A
   violation is 400: `invalid_client_metadata` at `/oauth2/register`, `invalid_request` at the admin API. A
   self-registration that leaves out `grant_types` means `authorization_code` only (RFC 7591) and is refused too: no
   grant is added silently.
2. **`none` is not an authentication method**, alone or next to a secret method. Every client gets a secret.
3. **PKCE is never required and still accepted (#274 stands).** `require_proof_key` leaves the admin API, so a request
   that names it, with any value, gets 400 as an unknown field. Every client is stored with `requireProofKey(false)`. A
   `code_challenge` that a client sends is still carried through the delegation and checked.
4. **An admin update cannot remove `refresh_token`.** It already cannot: `UpdateClientRequest` has no `grant_types`, and
   unknown fields are refused. A test pins this.

Unchanged: `client_credentials`-only clients, #429's checks at token time (defence in depth), and stored clients (every
database is disposable before launch, so there is no migration).

## Rulings: do not re-raise in reviews

- **Self-registration still refuses `client_credentials`; owned by #251** (owner, 2026-12-31), which adds the grant
  together with its server-assigned scopes. Until then a Third Party asking for all three CMD grants gets 400.
- **Public client support is #447** (exploratory, post-launch).
- **One `validateUpdate` method on the validator is #364.**

## Approaches

| Decision | Options | Chosen |
|---|---|---|
| `client_credentials` on self-registration | A: leave to #251. B: accept now with `FB=34_35`. C: accept with no scopes | **A**: the grant and its scopes are reviewed together |
| PKCE for clients with a secret | 1: never require, still accept. 2: remove PKCE | **1**: 2 reverses #274 and breaks Spring clients, which send PKCE by default |
