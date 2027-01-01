# OpenESPI Authorization Server Integration Guide

## Overview

This guide provides comprehensive instructions for integrating with the OpenESPI Authorization Server, including OAuth2 flows, ESPI compliance requirements, and practical implementation examples.

## Table of Contents

1. [Quick Start](#quick-start)
2. [Authentication Flows](#authentication-flows)
3. [Client Registration](#client-registration)
4. [ESPI Scope Implementation](#espi-scope-implementation)
5. [Integration Examples](#integration-examples)
6. [Testing and Validation](#testing-and-validation)
7. [Troubleshooting](#troubleshooting)

## Quick Start

### Prerequisites

- TLS 1.3 support in your application
- Valid X.509 client certificate (for ESPI compliance)
- Understanding of OAuth2 Authorization Code flow
- Green Button Alliance membership (for production)

### Basic Integration Steps

1. **Register your client application**
2. **Implement OAuth2 Authorization Code flow**
3. **Handle ESPI-specific scopes**
4. **Test compliance requirements**

## Authentication Flows

### 1. Authorization Code Flow (Standard)

#### Step 1: Authorization Request
```http
GET /oauth2/authorize?
  response_type=code&
  client_id=your-client-id&
  redirect_uri=https://yourapp.com/callback&
  scope=openid%20profile%20FB%3D4_5_15%3BIntervalDuration%3D3600%3BBlockDuration%3Dmonthly%3BHistoryLength%3D34128000&
  state=random-state-value&
  code_challenge=dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk&
  code_challenge_method=S256
```

#### Step 2: User Authentication and Consent
The user will be redirected to the authorization server where they:
1. Authenticate (if not already authenticated)
2. Review requested permissions
3. Grant or deny consent

#### Step 3: Authorization Response
```http
HTTP/1.1 302 Found
Location: https://yourapp.com/callback?
  code=authorization-code-value&
  state=random-state-value
```

#### Step 4: Token Exchange
```http
POST /oauth2/token
Content-Type: application/x-www-form-urlencoded
Authorization: Basic base64(client_id:client_secret)

grant_type=authorization_code&
code=authorization-code-value&
redirect_uri=https://yourapp.com/callback&
code_verifier=dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk
```

#### Step 5: Token Response

The access token is opaque (validated by introspection), and there is no `id_token`: the server has no OpenID
Connect (#134). The ESPI URIs come with it.
```json
{
  "access_token": "<opaque access token>",
  "token_type": "Bearer",
  "expires_in": 21599,
  "refresh_token": "<opaque refresh token>",
  "scope": "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
  "resourceURI": "https://dc.example.com/DataCustodian/espi/1_1/resource/Batch/Subscription/{subscriptionId}",
  "authorizationURI": "https://dc.example.com/DataCustodian/espi/1_1/resource/Authorization/{authorizationId}"
}
```

### 2. Certificate-based Authentication

Not available (#343). A `tls_client_auth` client needs its certificate subject DN in its settings, which neither
the admin client API nor RFC 7591 registration takes, so no such client can be created (#332). Clients
authenticate with `client_secret_basic` or `client_secret_post`.

## Client Registration

A Third Party registers itself through RFC 7591 at `/oauth2/register`, with an initial access token the Data
Custodian operator gives it (#252). An administrator can also create a client through the admin client API. Both
apply the same rules (#344); self-registration is narrower in three ways. Its grant types: the admin API accepts
`authorization_code`, `client_credentials` and `refresh_token`, with `refresh_token` required next to
`authorization_code`, since a customer grant lasts its term only through its refresh token (#434), while RFC 7591
registration requires exactly the three (see below). Its authentication method: only `client_secret_basic`. Its
scopes: only the Third Party scopes, with the server-assigned ones added. Both need at least
one redirect URI for `authorization_code`, an absolute http(s) URI with a host and no fragment, and https where
`espi.security.require-https-redirect-uris` is set; and only scopes the client could be granted through its own
grant types. A host name with an underscore is refused, so name a Docker service with `-` (e.g. `third-party`),
not `_`. In a self-registration a redirect URI has no comma and no control character or unpaired surrogate, and the
redirect URIs together (duplicates once, comma-joined) are at most 1000 characters; otherwise the answer is
`invalid_redirect_uri`.

### Registering through RFC 7591 (#251)

A registration names every one of these, or it is refused with `400 invalid_client_metadata` naming the field:
`client_name`, `redirect_uris`, `grant_types` (exactly `authorization_code`, `refresh_token` and `client_credentials`),
`scope` (at least one customer scope; the AS adds `FB=34_35` and `FB=36_40`), `software_id`, `software_version` and
`thirdPartyNotifyUri`, the URL at which the Data Custodian notifies the Third Party. Optional: `client_uri`, `logo_uri`,
`tos_uri`, `policy_uri`, `contacts`, `thirdPartyApplicationDescription`, `thirdPartyApplicationStatus`,
`thirdPartyApplicationType`, `thirdPartyApplicationUse`, `thirdPartyPhone` and `thirdPartyUserPortalScreenURI`.

```json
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

The `201` answer holds the registered values, `client_id`, `client_secret` (shown once), `registration_client_uri`
(the AS URL of this registration), `resourceURI` and, unless the operator turned it off, `registration_access_token`.
The Third Party finds its ApplicationInformation at the Data Custodian from `resourceURI`, not from
`registration_client_uri`.

The registration access token has scope `FB=36_40` and lasts 6 hours.

- `GET {registration_client_uri}` with the token returns the registration as JSON, without `client_secret`.
- `GET {resourceURI}` with the token returns the ApplicationInformation as Atom XML, with the real secrets.
- `POST /oauth2/token` with the client's own credentials and `scope=FB=36_40` returns a new token, with `resourceURI`
  and `authorizationURI`, and ends the old one.
- `PUT` and `DELETE` on the registration are not supported yet (405).

### 1. Admin Registration (Development)

Create the client with `POST /admin/oauth2/clients` and a body like this:

```json
{
  "client_name": "My Energy App",
  "redirect_uris": [
    "https://myapp.example.com/oauth/callback"
  ],
  "scopes": [
    "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"
  ],
  "grant_types": [
    "authorization_code",
    "refresh_token"
  ],
  "authentication_methods": [
    "client_secret_basic"
  ],
  "require_authorization_consent": true,
  "security_level": "high"
}
```

The fields are those of `CreateClientRequest` in `docs/openapi.yaml`; a request naming any other field is refused
with 400 `invalid_request`.

### 2. Admin Registration (Production)

The same API, from an operator's tool:

```http
POST /admin/oauth2/clients
Authorization: Bearer your-admin-token
Content-Type: application/json

{
  "client_name": "Production Energy App",
  "redirect_uris": ["https://app.example.com/callback"],
  "scopes": ["FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000"],
  "security_level": "high"
}
```

### 3. Certificate-based Client Registration

Not available: see "Certificate-based Authentication" above.

## ESPI Scope Implementation

### Understanding ESPI Scopes

ESPI scopes follow the format:
```
FB=x_y_z;IntervalDuration=nnn;BlockDuration=xxx;HistoryLength=nn
```

### Common ESPI Scope Examples

`IntervalDuration` and `HistoryLength` are both in **seconds** (REQ.21.6.1.2.1). `HistoryLength` is the most
history the Data Custodian makes available; it is not a month or day count (`HistoryLength=13` means 13 seconds).

#### 1. Hourly Data with Monthly Billing
```
FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000
```
- **FB=4_5_15**: Function Blocks 4, 5 and 15
- **IntervalDuration=3600**: 1-hour intervals
- **BlockDuration=monthly**: Monthly billing periods
- **HistoryLength=34128000**: 395 days (about 13 months) of history

#### 2. 15-minute Data with Daily Billing
```
FB=4_5_15;IntervalDuration=900;BlockDuration=daily;HistoryLength=2592000
```
- **IntervalDuration=900**: 15-minute intervals
- **BlockDuration=daily**: Daily summaries
- **HistoryLength=2592000**: 30 days of history

#### 3. Daily Data with Monthly Billing
```
FB=4_5_15;IntervalDuration=86400;BlockDuration=monthly;HistoryLength=63072000
```
- **IntervalDuration=86400**: Daily intervals (24 hours)
- **HistoryLength=63072000**: 730 days (about 24 months) of history

### Scope Validation

Before requesting a scope, validate its format:

```javascript
function validateESPIScope(scope) {
  const pattern = /^FB=[0-9]+_[0-9]+_[0-9]+;IntervalDuration=[0-9]+;BlockDuration=(monthly|daily|hourly);HistoryLength=[0-9]+$/;
  return pattern.test(scope);
}

// Example usage
const scope = "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";
if (validateESPIScope(scope)) {
  console.log("Valid ESPI scope");
} else {
  console.log("Invalid ESPI scope format");
}
```

### Requesting Multiple Scopes

You can request multiple scopes in a single authorization request:

```javascript
const scopes = [
  "openid",
  "profile", 
  "email",
  "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000",
  "FB=4_5_15;IntervalDuration=900;BlockDuration=daily;HistoryLength=604800"
];

const scopeString = scopes.join(" ");
// Result: "openid profile email FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000 FB=4_5_15;IntervalDuration=900;BlockDuration=daily;HistoryLength=604800"
```

## Integration Examples

### 1. JavaScript/Node.js Integration

#### OAuth2 Client Setup
```javascript
const { AuthorizationCode } = require('simple-oauth2');

const config = {
  client: {
    id: 'your-client-id',
    secret: 'your-client-secret'
  },
  auth: {
    tokenHost: 'https://authorization.greenbuttonalliance.org',
    tokenPath: '/oauth2/token',
    authorizePath: '/oauth2/authorize'
  }
};

const client = new AuthorizationCode(config);
```

#### Authorization URL Generation
```javascript
const authorizationUri = client.authorizeURL({
  redirect_uri: 'https://yourapp.com/callback',
  scope: 'openid profile FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000',
  state: generateRandomState()
});

console.log('Redirect to:', authorizationUri);
```

#### Token Exchange
```javascript
async function handleCallback(req, res) {
  const { code, state } = req.query;
  
  try {
    const result = await client.getToken({
      code: code,
      redirect_uri: 'https://yourapp.com/callback'
    });
    
    // Read the customer's data at the Data Custodian with this token
    const accessToken = result.token.access_token;
    const resourceURI = result.token.resourceURI;
    
  } catch (error) {
    console.error('Token exchange failed:', error);
  }
}
```

### 2. Java Integration

#### Spring Boot OAuth2 Client
```java
@Configuration
@EnableWebSecurity
public class OAuth2Config {
    
    @Bean
    public ClientRegistrationRepository clientRegistrationRepository() {
        return new InMemoryClientRegistrationRepository(
            espiClientRegistration()
        );
    }
    
    private ClientRegistration espiClientRegistration() {
        return ClientRegistration.withRegistrationId("espi")
            .clientId("your-client-id")
            .clientSecret("your-client-secret")
            .clientAuthenticationMethod(ClientAuthenticationMethod.CLIENT_SECRET_BASIC)
            .authorizationGrantType(AuthorizationGrantType.AUTHORIZATION_CODE)
            .redirectUri("{baseUrl}/login/oauth2/code/{registrationId}")
            .scope("openid", "profile", "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000")
            .authorizationUri("https://authorization.greenbuttonalliance.org/oauth2/authorize")
            .tokenUri("https://authorization.greenbuttonalliance.org/oauth2/token")
            .clientName("ESPI Client")
            .build();
    }
}
```

### 3. Python Integration

#### OAuth2 Client with requests-oauthlib
```python
from requests_oauthlib import OAuth2Session

class ESPIOAuth2Client:
    def __init__(self, client_id, client_secret, redirect_uri):
        self.client_id = client_id
        self.client_secret = client_secret
        self.redirect_uri = redirect_uri
        self.authorization_base_url = 'https://authorization.greenbuttonalliance.org/oauth2/authorize'
        self.token_url = 'https://authorization.greenbuttonalliance.org/oauth2/token'
    
    def get_authorization_url(self, scopes):
        oauth = OAuth2Session(self.client_id, scope=scopes, redirect_uri=self.redirect_uri)
        authorization_url, state = oauth.authorization_url(self.authorization_base_url)
        return authorization_url, state
    
    def get_token(self, authorization_response, state):
        oauth = OAuth2Session(self.client_id, state=state, redirect_uri=self.redirect_uri)
        token = oauth.fetch_token(
            self.token_url,
            authorization_response=authorization_response,
            client_secret=self.client_secret
        )
        return token
```

#### Usage Example
```python
# Initialize client
client = ESPIOAuth2Client(
    client_id='your-client-id',
    client_secret='your-client-secret',
    redirect_uri='https://yourapp.com/callback'
)

# Get authorization URL
scopes = [
    'openid',
    'profile',
    'FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000'
]
auth_url, state = client.get_authorization_url(scopes)
print(f'Please go to {auth_url} and authorize access.')

# After user authorization, exchange code for token
authorization_response = input('Paste the full redirect URL here:')
token = client.get_token(authorization_response, state)
```

### 4. cURL Examples

#### Authorization Code Exchange
```bash
curl -X POST https://authorization.greenbuttonalliance.org/oauth2/token \
  -H "Content-Type: application/x-www-form-urlencoded" \
  -H "Authorization: Basic $(echo -n 'client_id:client_secret' | base64)" \
  -d "grant_type=authorization_code" \
  -d "code=authorization_code_value" \
  -d "redirect_uri=https://yourapp.com/callback"
```

#### Token Introspection
```bash
curl -X POST https://authorization.greenbuttonalliance.org/oauth2/introspect \
  -H "Content-Type: application/x-www-form-urlencoded" \
  -H "Authorization: Basic $(echo -n 'client_id:client_secret' | base64)" \
  -d "token=eyJhbGciOiJSUzI1NiIs..."
```

## Testing and Validation

### 1. ESPI Compliance Testing

#### Scope Validation Test
```javascript
const testScopes = [
  "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000", // Valid
  "FB=4_5_15;IntervalDuration=900;BlockDuration=daily;HistoryLength=2592000",    // Valid
  "FB=4_5_15;IntervalDuration=invalid;BlockDuration=monthly;HistoryLength=34128000", // Invalid
  "FB=4_5_15;IntervalDuration=3600;BlockDuration=weekly;HistoryLength=34128000"     // Invalid (weekly not supported)
];

testScopes.forEach(scope => {
  console.log(`${scope}: ${validateESPIScope(scope) ? 'VALID' : 'INVALID'}`);
});
```

#### Certificate Authentication Test
```bash
# Test with client certificate
curl -X POST https://authorization.greenbuttonalliance.org/oauth2/token \
  --cert client.crt \
  --key client.key \
  --cacert ca.crt \
  -H "Content-Type: application/x-www-form-urlencoded" \
  -d "grant_type=authorization_code" \
  -d "code=authorization_code_value" \
  -d "redirect_uri=https://yourapp.com/callback"
```

### 2. Integration Testing

#### Test Authorization Flow
```javascript
describe('OAuth2 Integration', () => {
  test('should complete authorization code flow', async () => {
    // 1. Get authorization URL
    const authUrl = getAuthorizationUrl();
    expect(authUrl).toContain('https://authorization.greenbuttonalliance.org/oauth2/authorize');
    
    // 2. Simulate user authorization (in real test, use browser automation)
    const authCode = 'test-authorization-code';
    
    // 3. Exchange code for token
    const token = await exchangeCodeForToken(authCode);
    expect(token.access_token).toBeDefined();
    expect(token.token_type).toBe('Bearer');
  });
});
```

### 3. Performance Testing

#### Token Request Load Test
```javascript
const loadTest = async () => {
  const requests = [];
  const numRequests = 100;
  
  for (let i = 0; i < numRequests; i++) {
    requests.push(
      fetch('/oauth2/token', {
        method: 'POST',
        headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
        body: 'grant_type=client_credentials&scope=openid'
      })
    );
  }
  
  const start = Date.now();
  const responses = await Promise.all(requests);
  const duration = Date.now() - start;
  
  console.log(`${numRequests} requests completed in ${duration}ms`);
  console.log(`Average response time: ${duration / numRequests}ms`);
};
```

## Troubleshooting

### Common Issues and Solutions

#### 1. Invalid Scope Format
**Error**: `invalid_scope: ESPI scope format is invalid`

**Solution**: Verify scope syntax matches the pattern:
```
FB=x_y_z;IntervalDuration=nnn;BlockDuration=xxx;HistoryLength=nn
```

**Example Fix**:
```javascript
// Wrong
const scope = "FB=4.5.15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";

// Correct
const scope = "FB=4_5_15;IntervalDuration=3600;BlockDuration=monthly;HistoryLength=34128000";
```

#### 2. TLS Version Issues
**Error**: `SSL handshake failed`

**Solution**: Ensure your client supports TLS 1.3:
```javascript
// Node.js example
const https = require('https');
const options = {
  secureProtocol: 'TLSv1_3_method',
  // other options
};
```

#### 3. Certificate Authentication Failures
**Error**: `invalid_client: Certificate authentication failed`

**Checklist**:
- Certificate is valid and not expired
- Certificate chain is complete
- Client certificate is registered with the authorization server
- Certificate Subject DN matches registered value

#### 4. Token Expiration
**Error**: `invalid_token: Token has expired`

**Solution**: Implement token refresh:
```javascript
async function refreshToken(refreshToken) {
  const response = await fetch('/oauth2/token', {
    method: 'POST',
    headers: { 'Content-Type': 'application/x-www-form-urlencoded' },
    body: `grant_type=refresh_token&refresh_token=${refreshToken}`
  });
  
  if (!response.ok) {
    throw new Error('Token refresh failed');
  }
  
  return await response.json();
}
```

#### 5. CORS Issues (Browser Integration)
**Error**: `CORS policy: No 'Access-Control-Allow-Origin' header`

**Solution**: Use proper OAuth2 flow with redirects instead of direct AJAX calls for authorization.

### Debug Mode

Enable debug logging on a development machine only. Keep a deployed server at `INFO` (the default): at `DEBUG` it
writes failure details and grant keys to the log.
```yaml
logging:
  level:
    org.greenbuttonalliance.espi.authserver: DEBUG
    org.springframework.security.oauth2: DEBUG
```

### Support and Resources

- **Documentation**: https://docs.greenbuttonalliance.org
- **GitHub Issues**: https://github.com/greenbuttonalliance/openespi-authorization-server/issues
- **Community Forum**: https://community.greenbuttonalliance.org
- **ESPI Specification**: https://www.naesb.org/espi

---

*This integration guide is for OpenESPI Authorization Server v1.0.0 with NAESB ESPI 4.0 compliance.*