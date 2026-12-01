# OpenESPI Authorization Server API Documentation

## Overview

The OpenESPI Authorization Server provides OAuth 2.0 authorization for Green Button (NAESB REQ.21 ESPI) Third Parties and Data Custodians, built on Spring Authorization Server (Spring Security 7). It issues opaque access tokens only; there is no OpenID Connect (#134).

Only the admin client API below is kept in step with the server (#343). The other sections (DataCustodian integration, `/userinfo`, error formats, SDKs, rate limiting) have not been checked against it and may describe features the server does not have.

## Table of Contents

1. [Authentication & Authorization](#authentication--authorization)
2. [OAuth2 Client Management API](#oauth2-client-management-api)
3. [DataCustodian Integration API](#datacustodian-integration-api)
4. [OIDC UserInfo Endpoint](#oidc-userinfo-endpoint)
5. [OAuth2 Standard Endpoints](#oauth2-standard-endpoints)
6. [Error Handling](#error-handling)
7. [Security Requirements](#security-requirements)
8. [ESPI Compliance](#espi-compliance)

## Base URL

```
https://authorization.greenbuttonalliance.org
```

## Authentication & Authorization

### API Authentication Methods

1. **Bearer Token**: For API endpoints (opaque tokens; the admin APIs also take an administrator's session with password and passkey)
2. **Basic Authentication**: For client credentials (`client_secret_basic`; `client_secret_post` and public clients with PKCE are also supported)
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

## DataCustodian Integration API

### Base Path: `/api/v1/datacustodian`

#### 1. Verify User

**Endpoint**: `POST /api/v1/datacustodian/verify-user`

**Description**: Verify user credentials with DataCustodian

**Request Body**:
```json
{
  "username": "customer@example.com",
  "password": "userPassword123"
}
```

**Response Example**:
```json
{
  "verified": true,
  "customerId": "customer-123",
  "customerType": "RESIDENTIAL",
  "message": "User verified successfully"
}
```

#### 2. Get Retail Customer Info

**Endpoint**: `GET /api/v1/datacustodian/customers/{customerId}`

**Description**: Retrieve retail customer information

**Path Parameters**:
- `customerId`: DataCustodian customer identifier

**Response Example**:
```json
{
  "customerId": "customer-123",
  "username": "customer@example.com",
  "firstName": "John",
  "lastName": "Doe",
  "email": "customer@example.com",
  "customerType": "RESIDENTIAL",
  "accountNumber": "ACC-789456",
  "serviceTerritory": "Northern California",
  "enrollmentDate": "2023-05-15T00:00:00Z",
  "status": "ACTIVE"
}
```

#### 3. Get Usage Points

**Endpoint**: `GET /api/v1/datacustodian/customers/{customerId}/usage-points`

**Description**: Retrieve usage points for a customer

**Response Example**:
```json
{
  "customerId": "customer-123",
  "usagePoints": [
    {
      "usagePointId": "up-001",
      "usagePointUUID": "550e8400-e29b-41d4-a716-446655440000",
      "serviceCategory": "ELECTRICITY",
      "serviceKind": "ENERGY",
      "meterNumber": "MTR-001",
      "serviceAddress": "123 Main St, Anytown, CA 94000",
      "status": "ACTIVE",
      "installationDate": "2023-01-15T00:00:00Z"
    }
  ]
}
```

#### 4. Validate Scope Access

**Endpoint**: `POST /api/v1/datacustodian/validate-scope`

**Description**: Validate if a customer has access to specific ESPI scopes

**Request Body**:
```json
{
  "customerId": "customer-123",
  "scopes": [
    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"
  ]
}
```

**Response Example**:
```json
{
  "customerId": "customer-123",
  "scopeValidation": [
    {
      "scope": "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
      "valid": true,
      "accessLevel": "READ",
      "restrictions": [],
      "usagePointsAuthorized": ["up-001", "up-002"]
    }
  ]
}
```

#### 5. Create Authorization Grant

**Endpoint**: `POST /api/v1/datacustodian/authorization-grants`

**Description**: Create an authorization grant in DataCustodian

**Request Body**:
```json
{
  "customerId": "customer-123",
  "thirdPartyId": "espi-third-party-001",
  "scopes": [
    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"
  ],
  "usagePointIds": ["up-001"],
  "expirationDate": "2025-01-16T00:00:00Z"
}
```

**Response Example**:
```json
{
  "grantId": "grant-456",
  "customerId": "customer-123",
  "thirdPartyId": "espi-third-party-001",
  "scopes": [
    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"
  ],
  "usagePointIds": ["up-001"],
  "status": "ACTIVE",
  "createdAt": "2024-01-16T15:30:00Z",
  "expirationDate": "2025-01-16T00:00:00Z"
}
```

#### 6. Integration Health Check

**Endpoint**: `GET /api/v1/datacustodian/health`

**Description**: Check DataCustodian integration health

**Response Example**:
```json
{
  "status": "HEALTHY",
  "datacustodianVersion": "3.5.0",
  "connectionStatus": "CONNECTED",
  "responseTime": 45,
  "lastSuccessfulCall": "2024-01-16T15:29:30Z",
  "metrics": {
    "totalRequests": 1250,
    "successfulRequests": 1247,
    "failedRequests": 3,
    "averageResponseTime": 42
  }
}
```

## OIDC UserInfo Endpoint

### Endpoint: `/userinfo`

**Description**: OpenID Connect UserInfo endpoint with ESPI-specific claims

**Methods**: `GET`, `POST`

**Authentication**: Bearer token with `openid` scope

#### Request Examples

**GET Request**:
```http
GET /userinfo
Authorization: Bearer eyJhbGciOiJSUzI1NiIs...
Accept: application/json
```

**POST Request**:
```http
POST /userinfo
Authorization: Bearer eyJhbGciOiJSUzI1NiIs...
Content-Type: application/x-www-form-urlencoded

access_token=eyJhbGciOiJSUzI1NiIs...
```

#### Response Examples

**Standard OIDC Claims** (profile scope):
```json
{
  "sub": "customer@example.com",
  "name": "John Doe",
  "given_name": "John",
  "family_name": "Doe",
  "preferred_username": "customer@example.com",
  "locale": "en-US",
  "zoneinfo": "America/Los_Angeles",
  "updated_at": "2024-01-15T10:30:00Z"
}
```

**ESPI Claims** (ESPI scopes):
```json
{
  "sub": "customer@example.com",
  "name": "John Doe",
  "email": "customer@example.com",
  "email_verified": true,
  "customer_id": "customer-123",
  "customer_type": "RESIDENTIAL",
  "account_number": "ACC-789456",
  "service_territory": "Northern California",
  "espi_scopes": [
    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"
  ],
  "datacustodian_grant_id": "grant-456",
  "authorized_usage_points": ["up-001", "up-002"],
  "usage_point_details": [
    {
      "usage_point_id": "up-001",
      "usage_point_uuid": "550e8400-e29b-41d4-a716-446655440000",
      "service_category": "ELECTRICITY",
      "service_kind": "ENERGY",
      "meter_number": "MTR-001",
      "service_address": "123 Main St, Anytown, CA 94000",
      "status": "ACTIVE"
    }
  ],
  "gba_version": "2024.1",
  "espi_version": "4.0",
  "data_rights": [
    "ENERGY_USAGE_DATA",
    "HOURLY_INTERVALS",
    "MONTHLY_BILLING_DATA"
  ],
  "aud": "third_party_client",
  "iss": "https://authorization.greenbuttonalliance.org",
  "iat": "2024-01-15T10:00:00Z",
  "exp": "2024-01-15T16:00:00Z",
  "auth_time": "2024-01-15T10:00:00Z",
  "scope": "openid profile email FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"
}
```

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
- `code_challenge`: PKCE code challenge (optional but recommended)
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
| `invalid_client_metadata` | 400 | Any other metadata outside the ESPI registration rules |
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
- **none**: a public client, authenticated by its PKCE `code_verifier` only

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