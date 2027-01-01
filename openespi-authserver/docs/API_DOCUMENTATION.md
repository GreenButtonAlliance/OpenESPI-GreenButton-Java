# OpenESPI Authorization Server API Documentation

## Overview

The OpenESPI Authorization Server provides OAuth 2.0 authorization for Green Button (NAESB REQ.21 ESPI) Third Parties and Data Custodians, built on Spring Authorization Server (Spring Security 7). It issues opaque access tokens only; there is no OpenID Connect (#134).

Only the admin client API below is kept in step with the server (#343). The other sections (error formats, SDKs, rate limiting) have not been checked against it and may describe features the server does not have.

## Table of Contents

1. [Authentication & Authorization](#authentication--authorization)
2. [OAuth2 Client Management API](#oauth2-client-management-api)
3. [OAuth2 Standard Endpoints](#oauth2-standard-endpoints)
4. [Error Handling](#error-handling)
5. [Security Requirements](#security-requirements)
6. [ESPI Compliance](#espi-compliance)

## Base URL

```
https://authorization.greenbuttonalliance.org
```

## Authentication & Authorization

### API Authentication Methods

1. **Bearer Token**: For API endpoints (opaque tokens; the admin APIs also take an administrator's session with password and passkey)
2. **Basic Authentication**: For client credentials (`client_secret_basic`; `client_secret_post` is also supported)
3. **Certificate-based** (`tls_client_auth`): not available through the admin client API, which cannot set a client's certificate subject DN (#332)

### Required Headers

```http
Authorization: Bearer <access_token>
Content-Type: application/json
Accept: application/json
User-Agent: YourApp/1.0
```

## OAuth2 Client Management API

### Base Path: `/admin/oauth2/clients`

The admin client API is described in one place (#343): **[OAUTH2_CLIENT_MANAGEMENT_API.md](OAUTH2_CLIENT_MANAGEMENT_API.md)**,
with the request and response schemas in **[openapi.yaml](openapi.yaml)**, which `ClientManagementOpenApiTest`
keeps in step with the server.

| Endpoint | Purpose |
|---|---|
| `GET /admin/oauth2/clients` | List clients, paged and filtered (`status`, `securityLevel`, `espiVersion`, `search`) |
| `POST /admin/oauth2/clients` | Create a client |
| `GET /admin/oauth2/clients/{clientId}` | One client |
| `PUT /admin/oauth2/clients/{clientId}` | Change its name, redirect URIs, scopes and ESPI limits |
| `PUT /admin/oauth2/clients/{clientId}/status` | Suspend, revoke or reactivate it (#345) |
| `DELETE /admin/oauth2/clients/{clientId}` | Delete it with its authorizations |
| `DELETE /admin/oauth2/clients/{clientId}/tokens` | Revoke all its tokens (#349) |
| `POST /admin/oauth2/tokens/revoke` | Revoke one access token, sent in the form body (#360) |

All need `ROLE_ADMIN` or `ROLE_DC_ADMIN`. A new or updated client must meet the rules RFC 7591 registration
(`/oauth2/register`) also applies (#344). An error is `{"status":"error","error":"invalid_request","message":...}`
(400) or `server_error` (500); an unknown client is 404 with no body.

The client API moved from `/api/v1/oauth2/clients` to `/admin/oauth2/clients`, and `POST /bulk` was removed (#344).

## OAuth2 Standard Endpoints

### Authorization Endpoint

**Endpoint**: `/oauth2/authorize`

**Description**: OAuth2 authorization endpoint

**Parameters**:
- `response_type`: `code` (authorization code flow)
- `client_id`: Client identifier
- `redirect_uri`: Callback URI
- `scope`: Requested scopes (space-separated)
- `state`: CSRF protection parameter
- `code_challenge`: PKCE code challenge (optional: ESPI does not require PKCE; enforced when sent)
- `code_challenge_method`: `S256` for PKCE

**Example**:
```http
GET /oauth2/authorize?response_type=code&client_id=espi-third-party-001&redirect_uri=https://app.example.com/callback&scope=openid%20profile%20FB%3D4_5_15%3BIntervalDuration%3D3600%3BBlockDuration%3Dmonthly%3BHistoryLength%3D34128000&state=xyz123&code_challenge=dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk&code_challenge_method=S256
```

### Token Endpoint

**Endpoint**: `/oauth2/token`

**Description**: OAuth2 token endpoint

**Method**: `POST`

**Content-Type**: `application/x-www-form-urlencoded`

**Authorization Code Grant**:
```http
POST /oauth2/token
Content-Type: application/x-www-form-urlencoded
Authorization: Basic ZXNwaS10aGlyZC1wYXJ0eS0wMDE6c2VjcmV0

grant_type=authorization_code&code=ABC123&redirect_uri=https://app.example.com/callback&code_verifier=dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk
```

**Refresh Token Grant**:
```http
POST /oauth2/token
Content-Type: application/x-www-form-urlencoded
Authorization: Basic ZXNwaS10aGlyZC1wYXJ0eS0wMDE6c2VjcmV0

grant_type=refresh_token&refresh_token=def456
```

**Response**:
```json
{
  "access_token": "eyJhbGciOiJSUzI1NiIs...",
  "token_type": "Bearer",
  "expires_in": 3600,
  "refresh_token": "def456",
  "scope": "openid profile FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
  "id_token": "eyJhbGciOiJSUzI1NiIs..."
}
```

### Token Introspection

**Endpoint**: `/oauth2/introspect`

**Description**: OAuth2 token introspection endpoint

**Method**: `POST`

**Request**:
```http
POST /oauth2/introspect
Content-Type: application/x-www-form-urlencoded
Authorization: Basic ZXNwaS10aGlyZC1wYXJ0eS0wMDE6c2VjcmV0

token=eyJhbGciOiJSUzI1NiIs...
```

**Response**:
```json
{
  "active": true,
  "sub": "customer@example.com",
  "aud": "espi-third-party-001",
  "iss": "https://authorization.greenbuttonalliance.org",
  "exp": 1642262400,
  "iat": 1642258800,
  "scope": "openid profile FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
  "client_id": "espi-third-party-001",
  "token_type": "Bearer"
}
```

### Token Revocation

**Endpoint**: `/oauth2/revoke`

**Description**: OAuth2 token revocation endpoint

**Method**: `POST`

**Request**:
```http
POST /oauth2/revoke
Content-Type: application/x-www-form-urlencoded
Authorization: Basic ZXNwaS10aGlyZC1wYXJ0eS0wMDE6c2VjcmV0

token=eyJhbGciOiJSUzI1NiIs...&token_type_hint=access_token
```

**Response**: `200 OK` (empty body)

### Client Registration (RFC 7591 and 7592, #251)

```http
POST /oauth2/register
Authorization: Bearer {initial access token, scope client.create}
Content-Type: application/json

{
  "client_name": "My Energy App",
  "redirect_uris": ["https://myapp.example.com/oauth/callback"],
  "grant_types": ["authorization_code", "refresh_token", "client_credentials"],
  "scope": "FB=4_5_15_17;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
  "software_id": "6d1f0c3a-84b2-5e97-a3c1-2f7b9e4d8a60",
  "software_version": "1.0",
  "thirdPartyNotifyUri": "https://myapp.example.com/notify"
}
```

Required: `client_name`, `redirect_uris`, `grant_types` (exactly the three shown), `scope`, `software_id`,
`software_version` and `thirdPartyNotifyUri`. The optional members are listed in the
[integration guide](INTEGRATION_GUIDE.md#registering-through-rfc-7591-251). Unknown members are ignored.

**Response**: `201 Created`, JSON: the registered values, `client_id`, `client_secret` (shown once),
`client_id_issued_at`, `client_secret_expires_at` (`0`), `registration_client_uri`
(`{issuer}/oauth2/register/{client_id}`), `resourceURI` (the ApplicationInformation URL at the Data Custodian) and
`registration_access_token` (scope `FB=36_40`, 6 hours) unless the operator withholds it. `503` with
`{"error":"server_error"}` when the Data Custodian cannot record the client: nothing was registered, and the initial
access token can be used again.

```http
GET /oauth2/register/{client_id}
Authorization: Bearer {registration access token}
```

**Response**: `200 OK` with `Cache-Control: no-store`: the same members, without `client_secret`, and
`registration_access_token` equal to the token presented.

| Status | When |
|--------|------|
| `401` with a `Bearer` challenge | No token, an unknown, expired or replaced token, or a client that is not active |
| `403` `access_denied` | Another client's id (whether or not it exists), or a token that is not a registration access token. One answer for all of these |
| `405` with `Allow: GET` | Any other method with a valid token. `PUT` and `DELETE` are not supported yet |

A new registration access token comes from the token endpoint: `grant_type=client_credentials`, `scope=FB=36_40`,
with the client's own credentials. The answer adds `resourceURI` and `authorizationURI`, and the old token stops
working.

## Error Handling

### Error Response Formats

The OAuth 2.0 endpoints (`/oauth2/token`, `/oauth2/introspect`, `/oauth2/revoke`, `/oauth2/register`) answer
RFC 6749 / RFC 7591 errors:

```json
{
  "error": "invalid_client"
}
```

with `error_description` and `error_uri` where the server gives them. The admin client API answers its own form
(#343):

```json
{
  "status": "error",
  "error": "invalid_request",
  "message": "redirect_uris is required for an authorization_code client"
}
```

`error` is `invalid_request` (400) or `server_error` (500, the cause logged, not returned); an unknown client is 404
with no body.

### Common Error Codes

#### OAuth2 Errors

| Error Code | HTTP Status | Description |
|------------|-------------|-------------|
| `invalid_request` | 400 | Malformed request |
| `invalid_client` | 401 | Invalid client credentials |
| `invalid_grant` | 400 | Invalid authorization grant |
| `unauthorized_client` | 401 | Client not authorized for grant type |
| `unsupported_grant_type` | 400 | Grant type not supported |
| `invalid_scope` | 400 | Invalid scope value |
| `access_denied` | 403 | User denied authorization |
| `server_error` | 500 | Internal server error |

#### Registration Errors (RFC 7591)

| Error Code | HTTP Status | Description |
|------------|-------------|-------------|
| `invalid_redirect_uri` | 400 | A redirect URI is not an absolute http(s) URI with a host and no fragment, or not https where required. A host name with an underscore is refused: name a Docker service with `-`, not `_` |
| `invalid_client_metadata` | 400 | A required member is missing, or any other metadata is outside the ESPI registration rules; the message names the member |
| `server_error` | 503 | The Data Custodian could not record the client; nothing was registered |
| `invalid_token` | 401 | No or an unknown initial access token |
| `insufficient_scope` | 403 | The initial access token lacks `client.create` |

## Security Requirements

### TLS Requirements

- **TLS 1.3 ONLY**: NAESB ESPI 4.0 compliance requirement
- **Perfect Forward Secrecy (PFS)**: Required cipher suites
- **Certificate Validation**: Strict certificate chain validation

### Authentication Requirements

#### API Access
- **Bearer Token**: Required for all API endpoints
- **Scope Validation**: Endpoints validate required scopes
- **Rate Limiting**: Applied per client/user

#### Client Authentication
- **client_secret_basic**: HTTP Basic authentication
- **client_secret_post**: Form parameters

`tls_client_auth` (certificate-based) cannot be set through the Client Management API: it needs the client's
certificate subject DN, which the API does not take (#332).

### ESPI 4.0 Security Features

- **Scope Validation**: a client is registered only with scopes it could be granted, and each grant only yields
  the scopes its type allows (`EspiGrantScopePolicy`, #344)
- **Audit Logging**: Comprehensive security event logging
- **Data Minimization**: Only authorized data access

## ESPI Compliance

### ESPI Scope Format

Green Button scopes follow the format:
```
FB=x_y_z;IntervalDuration=nnn;BlockDuration=xxx;HistoryLength=nn
```

**Examples**:
- `FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000`
- `FB=4_5_15;IntervalDuration=900;BlockDuration=daily;HistoryLength=2592000`

### Scope Parameters

| Parameter | Description | Values |
|-----------|-------------|---------|
| `FB` | Function Block version | `4_5_15`, `4_5_16`, etc. |
| `IntervalDuration` | Data interval in seconds | `900` (15min), `3600` (1hr) |
| `BlockDuration` | Billing period | `monthly`, `daily`, `hourly` |
| `HistoryLength` | Most history the Data Custodian makes available, **in seconds** (REQ.21.6.1.2.1) | `604800` (7 days), `2592000` (30 days), `31536000` (365 days), `34128000` (395 days). Not a month or day count: `13` means 13 seconds |

### Data Rights

Based on granted scopes, the following data rights are available:

| Data Right | Description | Required Scope |
|------------|-------------|----------------|
| `ENERGY_USAGE_DATA` | Basic energy usage | Any FB scope |
| `15_MINUTE_INTERVALS` | 15-minute interval data | `IntervalDuration=900` |
| `HOURLY_INTERVALS` | Hourly interval data | `IntervalDuration=3600` |
| `DAILY_USAGE_DATA` | Daily usage summaries | `BlockDuration=daily` |
| `MONTHLY_BILLING_DATA` | Monthly billing | `BlockDuration=monthly` |
| `ADMIN_ACCESS` | Administrative access | `DataCustodian_Admin_Access` |
| `UPLOAD_ACCESS` | Data upload | `Upload_Admin_Access` |

### Compliance Validation

The Authorization Server validates:
- ESPI scope format syntax
- Client certificate compliance
- TLS 1.3 enforcement
- Data access authorization
- Audit trail completeness

---

## Rate Limiting

Not implemented. A client's `rate_limit_per_minute` and `max_concurrent_sessions` are recorded by the admin client
API but not enforced, and no `X-RateLimit-*` headers are sent.

---

*The SDKs this page used to list do not exist; call the HTTP endpoints directly.*