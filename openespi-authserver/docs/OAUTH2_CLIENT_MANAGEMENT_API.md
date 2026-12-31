# OAuth2 Client Management API

## Overview

The OAuth2 Client Management API provides comprehensive CRUD operations for managing OAuth2 clients in the ESPI 4.0 Authorization Server. It also records the NAESB ESPI 4.0 data the Authorization Server keeps about each client.

## Authentication

All endpoints require `ROLE_ADMIN` or `ROLE_DC_ADMIN` authority.

## Base URL

```
/admin/oauth2/clients
```

This is the Authorization Server's one admin client API (#344). It was `/api/v1/oauth2/clients` until #344 part 3, and the client delete was `OAuthAdminController`'s; both are here now. Review date: if no operator tool or admin portal uses this API by 2027-06-30, it is deprecated and retired.

## Endpoints

### 1. List Clients

Retrieve a paginated list of OAuth2 clients with filtering and sorting capabilities.

**Endpoint:** `GET /admin/oauth2/clients`

**Parameters:**
- `page` (optional): Page number (default: 0)
- `size` (optional): Page size (default: 20, max: 100)
- `sortBy` (optional): Sort field - client_id, client_name, client_id_issued_at or last_used_at (default: client_id); any other value is 400
- `sortDirection` (optional): Sort direction - asc/desc (default: asc); any other value is 400
- `status` (optional): Filter by the status in force - active/suspended/revoked (see Update Client Status); any other value is 400
- `securityLevel` (optional): Filter by security level - standard/high/maximum; any other value is 400
- `espiVersion` (optional): Filter by ESPI version
- `search` (optional): Text the client name or client ID contains; `%` and `_` match only themselves

**Example Request:**
```http
GET /admin/oauth2/clients?page=0&size=10&status=active&search=data_custodian
Authorization: Bearer <access_token>
```

**Example Response:**
```json
{
  "clients": [
    {
      "id": "{id}",
      "client_id": "data_custodian_admin",
      "client_name": "DataCustodian Admin",
      "authentication_methods": ["client_secret_basic"],
      "grant_types": ["client_credentials"],
      "redirect_uris": [],
      "scopes": ["DataCustodian_Admin_Access"],
      "espi_version": "4.0",
      "security_level": "standard",
      "status": "active",
      "rate_limit_per_minute": 100,
      "max_concurrent_sessions": 5,
      "created_by": "system",
      "last_used_at": null,
      "business_category": null,
      "certification_status": "self_certified",
      "service_territory": null
    }
  ],
  "page": 0,
  "size": 10,
  "total_elements": 1,
  "total_pages": 1
}
```

The values are the V1 seed's and the V2 column defaults on a fresh PostgreSQL database, for a client that has not
been used yet.

### 2. Create Client

Create a new OAuth2 client with ESPI 4.0 compliance features.

**Endpoint:** `POST /admin/oauth2/clients`

**Request Body:**
```json
{
  "client_name": "Green Button Connect My Data",
  "client_name_prefix": "gbconnect",
  "client_description": "Official Green Button Connect My Data application for secure energy data sharing",
  "authentication_methods": ["client_secret_basic"],
  "grant_types": ["authorization_code", "refresh_token"],
  "redirect_uris": [
    "https://gbconnect.example.com/oauth/callback",
    "https://gbconnect.example.com/oauth/callback2"
  ],
  "post_logout_redirect_uris": [
    "https://gbconnect.example.com/logout"
  ],
  "scopes": [
    "openid",
    "profile",
    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
    "FB=4_5_16;IntervalDuration=900;BlockDuration=daily;HistoryLength=604800"
  ],
  "require_proof_key": true,
  "require_authorization_consent": true,
  "application_type": "WEB",
  "security_level": "high",
  "security_classification": "internal",
  "certification_status": "gba_certified",
  "business_category": "Energy Data Platform",
  "service_territory": "North America",
  "rate_limit_per_minute": 200,
  "max_concurrent_sessions": 10,
  "created_by": "admin_user"
}
```

**Response:**
```json
{
  "client_id": "gbconnect_1703505000000_a1b2c3d4",
  "client_secret": "aB3fG9kL2mN5qR8tV1wX4yZ7",
  "client_name": "Green Button Connect My Data",
  "created_at": "2024-01-15T12:00:00Z",
  "espi_version": "4.0"
}
```

`authentication_methods` takes `client_secret_basic` (the default), `client_secret_post` or `none`; any other value
is refused with 400 `invalid_request`. A client whose only method is `none` is public: the response has no
`client_secret`, the client always requires PKCE, and it cannot use `client_credentials`. A request naming a field
not shown above is refused, not ignored (#332).

The `client_id` is `client_name_prefix` (default `espi_client` when absent or null), `_`, the creation time in
milliseconds (13 digits), `_` and 8 hex digits. ESPI's `client_id` has at most 64 characters, so the prefix may have
1-41 letters, digits, `_` or `-`; any other prefix, including an empty or blank one, is refused with 400
`invalid_request`.

**The rules every client meets (#344).** A new client must meet the rules RFC 7591 registration
(`/oauth2/register`) applies too; they are one validator (`ClientMetadataValidator`). An update checks the redirect
URIs and the scopes it sets by the same rules, against the client's grant types; what it leaves unchanged is not
checked, so a client stored before these rules can still be renamed. A violation is 400 `invalid_request` and
nothing is saved:

- **grant types:** `authorization_code`, `client_credentials` and `refresh_token` only (default
  `authorization_code` and `refresh_token`). `authorization_code` requires `refresh_token`: a customer grant lasts its
  term only through its refresh token (#434);
- **authentication methods:** `client_secret_basic`, `client_secret_post` and `none` only, as above;
- **redirect URIs:** at least one for an `authorization_code` client. Each one, and each post-logout redirect URI,
  is an absolute `http` or `https` URI with a host and no fragment, and `https` only where
  `espi.security.require-https-redirect-uris` is set (the `prod` and `espi40` profiles, #298). The host is the one
  `java.net.URI` parses (RFC 2396: a host name or an IP address), with an optional port: a name with an underscore is refused, so name a Docker
  service with `-` (e.g. `third-party`), not `_`;
- **scopes:** none blank, and each one the client could be granted through its own grant types, by the rule the
  token endpoint applies: an administrative scope (`FB=34_35`, `FB=36_40`, `DataCustodian_Admin_Access`,
  `ThirdParty_Admin_Access`, ...) for `client_credentials`, a customer scope (`openid`, `profile`, or an ESPI
  Function Block scope a customer can grant) for `authorization_code`. A client is never registered with a scope
  it could never be given (default scopes: `openid`, `profile` and
  `FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000`).

Registration adds only the Third Party's own limits: exactly `authorization_code` and `refresh_token`,
`client_secret_basic`, and the ESPI Third Party scopes.

### 3. Get Client Details

Retrieve detailed information about a specific client.

**Endpoint:** `GET /admin/oauth2/clients/{clientId}`

**Example Response:**
```json
{
  "id": "{id}",
  "client_id": "gbconnect_1703505000000_a1b2c3d4",
  "client_name": "Green Button Connect My Data",
  "authentication_methods": ["client_secret_basic"],
  "grant_types": ["authorization_code", "refresh_token"],
  "redirect_uris": [
    "https://gbconnect.example.com/oauth/callback",
    "https://gbconnect.example.com/oauth/callback2"
  ],
  "scopes": [
    "openid",
    "profile",
    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"
  ],
  "espi_version": "4.0",
  "security_level": "high",
  "status": "active",
  "rate_limit_per_minute": 200,
  "max_concurrent_sessions": 10,
  "created_by": "admin_user",
  "last_used_at": "2024-01-15T11:45:00Z",
  "business_category": "Energy Data Platform",
  "certification_status": "gba_certified",
  "service_territory": "North America"
}
```

### 4. Update Client

Update an existing client's configuration.

**Endpoint:** `PUT /admin/oauth2/clients/{clientId}`

**Request Body:**
```json
{
  "client_name": "Updated Client Name",
  "redirect_uris": [
    "https://new-redirect.example.com/callback"
  ],
  "scopes": [
    "openid",
    "profile",
    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"
  ],
  "security_level": "maximum",
  "rate_limit_per_minute": 500,
  "max_concurrent_sessions": 20,
  "updated_by": "admin_user"
}
```

These are the only fields an update applies. Client settings (`require_proof_key`, `require_authorization_consent`),
authentication methods and grant types cannot be changed here: a request naming them, or any other field, is
refused with 400 `invalid_request` (#332).

**Response:**
```json
{
  "status": "success",
  "message": "Client updated successfully"
}
```

### 5. Update Client Status

Update a client's status (activate, suspend, revoke).

**Endpoint:** `PUT /admin/oauth2/clients/{clientId}/status`

**Request Body:**
```json
{
  "status": "suspended",
  "reason": "Security investigation in progress",
  "lock_duration_minutes": 1440,
  "updated_by": "security_admin"
}
```

**Response:**
```json
{
  "status": "success",
  "message": "Client status updated successfully"
}
```

`reason`, `lock_duration_minutes` and `updated_by` are optional. `lock_duration_minutes` (1 to 43200) applies only
with `suspended`, and with any other status it is refused with 400 `invalid_request`. The suspension then ends on its
own when that time has passed (`locked_until`, in whole seconds). Without it, a suspension lasts until the client is
set `active` again. A `revoked` client stays revoked until it is set `active` again. The audit record of the change
holds the status asked for, `lock_duration_minutes` and the resulting `locked_until`.

**A lock only ever restricts.** In the database, `client_status` is what only a status change ends, and
`locked_until` is a lock that ends on its own: it suspends an `active` client while it runs and never ends a stored
`suspended` or `revoked`. So a suspension with `lock_duration_minutes` is stored as `client_status = 'active'` with
`locked_until` set, and a suspension without it as `suspended` with no lock. There is no failure lockout (#353);
anything added later that sets a lock may only extend one, never shorten it. A status change is the administrator's act and
replaces the client's earlier state, whatever it was: a timed suspension of a `revoked` client ends when its lock
does, as setting the client `active` would end the revocation at once.

Client details and the list report the status in force, not the one stored: a client on a timed suspension is
`suspended` until its lock ends and `active` after. Both also give `locked_until` while it decides the status, that
is, while a timed suspension or lock is running on a client stored `active` (or NULL, the column default);
otherwise it is left out, so a `suspended` client without `locked_until` stays suspended until it is set `active`.
The list's `status` filter uses the same rule, and takes only `active`, `suspended` or `revoked` (an empty value
means no filter; any other value, including a blank one, is 400 `invalid_request`).

**What a status does (#345).** It takes effect on the client's next request, on every database:

- **`suspended`** (stored; until the client is set `active`) **or `revoked`**, or an `active` client whose `locked_until`
  is still in the future (a timed suspension, or a lock set by other means; it ends on its own):
  - the token endpoint refuses the client with 401 `invalid_client`, as for a wrong secret: no new access token, no
    refresh, no `client_credentials` token. The response does not say why;
  - the introspection and revocation endpoints refuse the client the same way;
  - `/oauth2/authorize` answers 400, as for an unknown `client_id`, without redirecting to the client and before the
    customer is sent to the Data Custodian;
  - the client's tokens already issued introspect as `active: false`, so the Data Custodian releases no data for
    them. They are not deleted.
  A customer still at the Data Custodian when the client is suspended gets an error page, and the client receives
  neither a code nor `access_denied`.
- **`active`** again, or the end of a timed suspension: the client works again at once, and its unexpired tokens
  introspect as active again.

While they last, `revoked` and `suspended` act the same. To end a client's tokens for good, revoke them
(`DELETE /admin/oauth2/clients/{clientId}/tokens`) or delete the client (`DELETE /admin/oauth2/clients/{clientId}`);
both delete its authorizations.

An unknown client
is 404 whatever the body holds, as long as it is JSON of the right shape; the body's values are checked after the
client is found (#344). The audit record names the signed-in administrator; `updated_by`, when given, is stored on
the client and kept in the audit record's data, and without it the client records the administrator.

The earlier `POST /api/v1/oauth2/clients/bulk` was removed (#344): change clients one at a time.

### 6. Revoke a Client's Tokens

Delete all of the client's authorizations, so that none of its access or refresh tokens works any longer and the
Data Custodian's introspection reports them inactive (#349). The client stays registered and can be authorized again.

**Endpoint:** `DELETE /admin/oauth2/clients/{clientId}/tokens`

**Response:**
```json
{
  "status": "revoked",
  "client_id": "{clientId}",
  "authorizations_deleted": 3
}
```

An unknown client, or one deleted meanwhile, is 404. The revocation is audited (`client_tokens_revoked`) under the
signed-in administrator, with the number of authorizations deleted.

### 7. Delete Client

Delete the client with its authorizations, consents and ESPI application info.

**Endpoint:** `DELETE /admin/oauth2/clients/{clientId}`

**Response:**
```json
{
  "status": "deleted",
  "client_id": "{clientId}",
  "authorizations_deleted": 3
}
```

An unknown client, or one deleted meanwhile, is 404. The delete is audited (`client_deleted`) under the signed-in
administrator, with the number of authorizations deleted.

### 8. Revoke One Access Token

Revoke an access token, with the authorization it belongs to. The token goes in a form body, as RFC 7009 sends it,
never in the URL, which access logs, proxies and browser history keep (#360); a request with a query string is 400.

**Endpoint:** `POST /admin/oauth2/tokens/revoke`

```http
POST /admin/oauth2/tokens/revoke
Content-Type: application/x-www-form-urlencoded

token=<access token>
```

**Response:** `{"status":"revoked","message":"Token successfully revoked"}`. An unknown token is 404, and the
response never repeats the token. Every attempt is audited (`token_revoked`) under the signed-in administrator, with
the client's `client_id` (`(unknown)` when the token or its client is not found); a 404 or a failure is recorded with
`success` false. The token itself is never recorded. This revocation takes no lock on the client.

An update, a status change, a revocation of all of a client's tokens (`DELETE /admin/oauth2/clients/{clientId}/tokens`)
and a delete of the same client never interleave: each locks the client's row, so one that finds the client deleted
meanwhile is 404, and an update never brings a deleted client back (#348).

## ESPI 4.0 Compliance Features

### Security Levels

- **standard**: Basic security requirements
- **high**: Enhanced security with additional monitoring
- **maximum**: Highest security level with strict controls

### Security Classifications

- **public**: Public information
- **internal**: Internal organizational use
- **confidential**: Sensitive business information
- **restricted**: Highly sensitive, restricted access

### Certification Status

- **self_certified**: Self-certified by the organization
- **third_party_certified**: Certified by an independent third party
- **gba_certified**: Certified by the Green Button Alliance

### Rate Limiting

All clients have configurable rate limits:
- Minimum: 1 request per minute
- Maximum: 10,000 requests per minute
- Default: 100 requests per minute

### Session Management

Concurrent session limits:
- Minimum: 1 session
- Maximum: 1,000 sessions
- Default: 5 sessions

## Error Responses

### Validation Errors (400 Bad Request)
```json
{
  "status": "error",
  "error": "invalid_request",
  "message": "redirect_uris is required for an authorization_code client"
}
```

The message quotes a request value only as printable ASCII, at most 64 characters.

### Not Found (404)

An unknown client, or one deleted meanwhile, is 404 with no body.

### Server Error (500)
```json
{
  "status": "error",
  "error": "server_error",
  "message": "Internal server error"
}
```

## Best Practices

### 1. Client Secret Security
- Store client secrets securely
- Rotate secrets regularly
- Never log or expose secrets in responses

### 2. Rate Limiting
- Set appropriate rate limits based on expected usage
- Monitor rate limit violations
- Implement exponential backoff for retries

### 3. Monitoring
- Per-client metrics, such as success rates and response times, are planned with Micrometer and the audit log (#322); the earlier metrics endpoint was removed in #234
- Set up alerts for security violations

### 4. ESPI Compliance
- Use ESPI-compliant scopes
- Set appropriate security levels
- Maintain proper certification status

## Configuration

### Application Properties

```yaml
espi:
  oauth2:
    client-management:
      default-rate-limit-per-minute: 100
      default-max-concurrent-sessions: 5
      enable-automatic-cleanup: true
      enable-security-monitoring: true
```

### Database Requirements

The API requires the following database tables:
- `oauth2_registered_client` (enhanced with ESPI 4.0 columns)
- `oauth2_audit_log`
- `espi_application_info`

Refer to the Flyway migration scripts for complete schema definitions.

## Security Considerations

1. **Authentication**: All endpoints require admin-level authentication
2. **Authorization**: Role-based access control (RBAC)
3. **Audit Logging**: All operations are logged for compliance
4. **Rate Limiting**: Built-in protection against abuse
5. **Input Validation**: Comprehensive validation of all inputs
6. **TLS 1.3**: All communications must use TLS 1.3 as per ESPI 4.0

## Support

For questions about this API, please contact the Green Button Alliance development team or refer to the NAESB ESPI 4.0 specification.