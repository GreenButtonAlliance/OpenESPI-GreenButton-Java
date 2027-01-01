# OpenESPI-AuthServer

[![CI/CD Pipeline](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/actions/workflows/ci.yml/badge.svg)](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/actions/workflows/ci.yml)
[![Java Version](https://img.shields.io/badge/Java-25-orange.svg)](https://www.oracle.com/java/technologies/javase/jdk25-archive-downloads.html)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2.0-brightgreen.svg)](https://spring.io/projects/spring-boot)
[![OAuth2](https://img.shields.io/badge/OAuth2-Authorization%20Server-blue.svg)](https://spring.io/projects/spring-authorization-server)
[![NAESB ESPI](https://img.shields.io/badge/NAESB-ESPI%204.0-green.svg)](https://www.naesb.org/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](https://www.apache.org/licenses/LICENSE-2.0)

This is the AuthServer module of the OpenESPI GreenButton Java monorepo. It is a modern Spring Boot 4.2 OAuth2 Authorization Server built with Spring Authorization Server 7.2 (Spring Security 7.2), providing secure authentication and authorization services for the Green Button ecosystem.

> **🚀 Migration Complete**: This module has been fully migrated to Spring Boot 4.2 with Java 25, featuring enterprise-grade OAuth2 flows, comprehensive testing suite, and NAESB ESPI 4.0 compliance with TLS 1.3 enforcement.

## Overview

This module provides OAuth2 Authorization Server capabilities as part of the OpenESPI GreenButton Java monorepo. It offers secure OAuth2 authorization flows compliant with Green Button Alliance ESPI standards, working seamlessly with the `openespi-datacustodian` resource server module.

**⚠️ ESPI Compliance Notice**: The ESPI standard requires **opaque access tokens**, not JWT tokens. This Authorization Server defaults to ESPI-compliant opaque tokens. JWT token support is experimental and may be considered for future ESPI versions.

## 🔄 CI/CD Status

| Build Stage | Status | Details |
|------------|--------|---------|
| **Build & Test** | [![CI/CD Pipeline](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/actions/workflows/ci.yml/badge.svg)](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/actions/workflows/ci.yml) | Java 25, Maven 3.9+, Spring Boot 4.2 |
| **Code Quality** | ![SonarCloud](https://img.shields.io/badge/SonarCloud-Configured-brightgreen.svg) | Code quality analysis on main branch |
| **Security Scan** | ![Security](https://img.shields.io/badge/Security-Trivy%20%2B%20OWASP-blue.svg) | OWASP dependency check, Trivy container scan |
| **Docker Build** | ![Docker](https://img.shields.io/badge/Docker-Multi--stage-blue.svg) | Automated container builds on main |
| **Integration Tests** | ![Tests](https://img.shields.io/badge/Tests-OAuth2%20Flows-green.svg) | End-to-end OAuth2 authorization testing |

### Pipeline Features
- ✅ **Java 25** with Maven 3.9+ compilation
- ✅ **Unit & Integration Tests** with JaCoCo coverage reporting
- ✅ **Security Scanning** with OWASP dependency check and Trivy
- ✅ **Code Quality** analysis with SonarCloud integration
- ✅ **Docker Container** builds with security hardening
- ✅ **OAuth2 Flow Testing** with live authorization server validation
- ✅ **Multi-Database Testing** with TestContainers (MySQL, PostgreSQL)
- ✅ **Artifact Management** with automated JAR and coverage uploads

### Key Features

#### 🚀 **Core OAuth2/OIDC Features**
- **Spring Authorization Server 7.2**: Modern OAuth2/OIDC implementation with Java 25
- **NAESB ESPI 4.0 Compliance**: TLS 1.3 ONLY enforcement with approved cipher suites
- **ESPI Opaque Tokens**: Standard ESPI-compliant opaque access tokens (default)
- **JWT Support (Experimental)**: Optional JWT tokens for future ESPI versions
- **Multi-Grant Support**: authorization_code, client_credentials, refresh_token flows
- **Dynamic Client Registration**: RFC 7591 compliant with ESPI validation

#### 🔐 **Security & Authentication**
- **Certificate-Based Authentication**: X.509 client certificate support with trust stores
- **HTTPS Enforcement**: Production-grade TLS 1.3 with Perfect Forward Secrecy
- **OAuth2 Consent Management**: Professional consent UI with granular permissions
- **Security Headers**: Comprehensive HSTS, CSP, and NAESB ESPI 4.0 compliance headers

#### 🛠️ **Enterprise Management**
- **OAuth2 Client Management API**: Comprehensive CRUD operations with pagination
- **Admin APIs**: Token and client management (client metrics are planned in #322)
- **Database-Backed Storage**: JDBC repository with MySQL, PostgreSQL, H2 support
- **Flyway Migrations**: Database schema management with ESPI 4.0 enhancements

#### 🐳 **DevOps & Deployment**
- **Docker Containerization**: Multi-stage builds with security hardening
- **Kubernetes Ready**: Helm charts and deployment manifests included
- **Monitoring Integration**: Prometheus metrics and Grafana dashboards
- **CI/CD Pipeline**: 5-stage GitHub Actions with security scanning

### Architecture

```
┌─────────────────────────────────────────────────────────────┐
│                OpenESPI Authorization Server                 │
├─────────────────────────────────────────────────────────────┤
│  OAuth2 Endpoints:                                          │
│  • /oauth2/authorize  (Authorization endpoint)              │
│  • /oauth2/token      (Token endpoint)                      │
│  • /oauth2/jwks       (JSON Web Key Set)                    │
│  • /authorize/delegate (customer login + consent at the DC) │
│                                                             │
│  Client Registration:                                       │
│  • /oauth2/register            (RFC 7591 client registration)│
│                                                             │
│  Admin Endpoints:                                           │
│  • /admin/oauth2/tokens        (Token revocation)          │
│  • /admin/oauth2/clients       (Client management)         │
├─────────────────────────────────────────────────────────────┤
│  ESPI Components:                                           │
│  • AuthorizeDelegateController (consent delegated to DC)   │
│  • OAuthAdminController        (Administrative APIs)       │
│  • JdbcRegisteredClientRepository (Database-backed clients) │
└─────────────────────────────────────────────────────────────┘
```

## 📊 Migration Status

### ✅ **Completed (Phase 1)**
| Component | Status | Details |
|-----------|--------|---------|
| **Database Migration** | ✅ Complete | Flyway scripts for MySQL/PostgreSQL with ESPI 4.0 enhancements |
| **OAuth2 Client Management** | ✅ Complete | RESTful CRUD API with pagination and bulk operations |
| **Customer Consent** | ✅ Delegated | Per-Function-Block consent is the Data Custodian's Authorization Screen, reached through `/authorize/delegate`; the AS has no consent page (#234) |
| **API Documentation** | ✅ Complete | OpenAPI 3.0, integration guides, Postman collections |
| **Certificate Authentication** | ✅ Complete | X.509 client certificates with trust store management |
| **Deployment Infrastructure** | ✅ Complete | Docker, Kubernetes, monitoring, CI/CD pipeline |
| **Spring Boot 4.2 Migration** | ✅ Complete | API compatibility fixes, Jakarta validation, OAuth2 updates |

### 📋 **Next Steps (Phase 2)**
- **Performance Optimization**: Redis caching, query optimization, load testing
- **Security Enhancements**: Automated certificate renewal, advanced monitoring
- **Production Monitoring**: Prometheus/Grafana integration, alerting rules
- **Documentation**: Interactive Swagger UI, SDK generation, tutorials

---

## Quick Start

### Prerequisites

- Java 25 or higher
- Maven 3.9+
- MySQL 8.0+ or PostgreSQL 13+ (for production)

### Local Development (H2 Database)

```bash
# Clone the monorepo (contains this module)
git clone https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java.git
cd OpenESPI-GreenButton-Java

# Build all modules including openespi-authserver
mvn clean install

# Run the AuthServer module with local H2 profile
# (the Spring profile is chosen with -Dspring-boot.run.profiles or SPRING_PROFILES_ACTIVE, never with -P;
# without either, spring-boot:run uses dev-mysql, and a packaged jar has no default profile)
cd openespi-authserver && mvn spring-boot:run -Dspring-boot.run.profiles=local

# No H2 console (#271): the AS database holds client secrets and tokens. To inspect data,
# run the dev-mysql or dev-postgresql profile and use a database client.
```

### MySQL Development

```bash
# Start MySQL and create database
mysql -u root -p
CREATE DATABASE oauth2_authserver;
CREATE USER 'openespi_user'@'localhost' IDENTIFIED BY 'openespi_password';
GRANT ALL PRIVILEGES ON oauth2_authserver.* TO 'openespi_user'@'localhost';

# Run the AuthServer module with MySQL profile
cd openespi-authserver && mvn spring-boot:run -Dspring-boot.run.profiles=dev-mysql
```

## Configuration

### ESPI Token Format

**Default (ESPI Compliant)**:
```yaml
espi:
  token:
    format: opaque  # ESPI standard - opaque access tokens
```

**Experimental JWT Support**:
```yaml
espi:
  token:
    format: jwt     # Experimental - for future ESPI versions
```

### Application Profiles

| Profile | Database | Purpose |
|---------|----------|---------|
| `local` | H2 in-memory | Local development |
| `dev-mysql` | MySQL | Development with persistent storage |
| `dev-postgresql` | PostgreSQL | Development with PostgreSQL |
| `prod` | Environment-specific | Production deployment |

### Environment Variables

For production deployment:

```bash
# Database Configuration
DB_URL=jdbc:mysql://localhost:3306/oauth2_authserver
DB_USERNAME=openespi_user
DB_PASSWORD=secure_password

# OAuth2 Configuration
OAUTH2_ISSUER_URI=https://auth.yourdomain.com
JWT_KEYSTORE_PATH=/path/to/keystore.p12
JWT_KEYSTORE_PASSWORD=keystore_password

# SSL Configuration (if using HTTPS)
SERVER_SSL_ENABLED=true
SERVER_SSL_KEYSTORE=/path/to/ssl-keystore.p12
SERVER_SSL_KEYSTORE_PASSWORD=ssl_password
```

## OAuth2 Flows

### Authorization Code Flow (Customer Consent)

```http
# 1. Authorization Request
GET /oauth2/authorize?
    response_type=code&
    client_id=third_party&
    redirect_uri=http://localhost:9090/callback&
    scope=FB=4_5_15;IntervalDuration=3600&
    state=random_state

# 2. User Login and Consent (via browser)

# 3. Authorization Code Response
HTTP/1.1 302 Found
Location: http://localhost:9090/callback?code=auth_code&state=random_state

# 4. Token Exchange
POST /oauth2/token
Content-Type: application/x-www-form-urlencoded
Authorization: Basic dGhpcmRfcGFydHk6c2VjcmV0

grant_type=authorization_code&
code=auth_code&
redirect_uri=http://localhost:9090/callback&
client_id=third_party
```

### PKCE: accepted, not required (#274)

**REQ.21 v4.1 does not require PKCE (RFC 7636) and never mentions it.** Its User Authorization section,
REQ.21.6.1.2, calls for "OAuth 2.0, as documented in IETF RFC 6749, and applicable IETF RFC updates". RFC 9700
updates RFC 6749, and its section 2.1.1 says an authorization server must support PKCE and enforce it when a client
sends a `code_challenge`.

What this server does:

- **No client is required to use PKCE.** `third_party`, RFC 7591 registrations and the client-management API all
  store `requireProofKey(false)`, so an ESPI Third Party without PKCE always works. The client-management API has no
  setting to require it (#434).
- **Every client has a secret.** ESPI has no public clients (authentication method `none`), so both ways of
  registering refuse one (#434). Support for them is tracked in #447.
- **A `code_challenge` (S256) is enforced.** The challenge is carried through the Data Custodian delegation
  (`/authorize/delegate` → DC → `/oauth2/authorize/continue` → replayed `/oauth2/authorize`). The code is minted with
  it, and `/oauth2/token` requires the matching `code_verifier`.
- **A `code_verifier` for a code minted without a challenge** is refused (`invalid_grant`): RFC 9700 4.8.2 calls it
  a downgrade.
- **Support is advertised:** `/.well-known/oauth-authorization-server` lists `code_challenge_methods_supported:
  ["S256"]`.

### Client Credentials Flow (Admin Access)

```http
POST /oauth2/token
Content-Type: application/x-www-form-urlencoded
Authorization: Basic ZGF0YV9jdXN0b2RpYW5fYWRtaW46c2VjcmV0

grant_type=client_credentials&
scope=DataCustodian_Admin_Access
```

### Token Structure

**ESPI Standard (Default)**: Opaque access tokens as per ESPI specification

**Experimental JWT Support**: Optional JWT tokens include custom claims:

```json
{
  "sub": "customer@example.com",
  "aud": "third_party",
  "iss": "http://localhost:9999",
  "exp": 1735689600,
  "iat": 1735686000,
  "scope": ["FB=4_5_15;IntervalDuration=3600", "openid"],
  "authorizationURI": "http://localhost:8080/espi/1_1/resource/Authorization/9d4b7e21-3c6a-5f80-b2d9-6e1a4c8f7b35",
  "resourceURI": "http://localhost:8080/espi/1_1/resource/",
  "espi_version": "1.1",
  "espi_client_type": "customer",
  "espi_grant_type": "authorization_code",
  "data_custodian_endpoint": "http://localhost:8080",
  "client_name": "ThirdParty Application"
}
```

## API Endpoints

### OAuth2 Standard Endpoints

- `GET /oauth2/authorize` - Authorization endpoint
- `POST /oauth2/token` - Token endpoint  
- `GET /oauth2/jwks` - JSON Web Key Set
- `POST /oauth2/revoke` - Token revocation
- `POST /oauth2/introspect` - Token introspection
- `GET /.well-known/oauth-authorization-server` - Discovery endpoint

### Client Registration

- `POST /oauth2/register` - OAuth 2.0 Dynamic Client Registration (RFC 7591), bearer `client.create` initial access token
- `GET /oauth2/register/{client_id}` - Read a client's registration (RFC 7592), bearer registration access token

### ESPI Custom Endpoints

- `GET /authorize/delegate` - Delegates the customer's login and per-Function-Block consent to the Data Custodian (signed handoff); the AS has no consent page of its own (#234)
- `GET /oauth2/authorize/continue` - Receives the Data Custodian's signed return handoff and resumes the authorization request. Each delegation has its own AS-generated correlation id (never the Third Party's `state`, #331); the customer's approval is kept in the session under it for 5 minutes, and only the resumed `/oauth2/authorize` naming it (`espi_delegation`) is signed in and consented from it. No AS sign-in or consent is saved, so two authorizations in one browser cannot mix, and every authorization goes through the Data Custodian (#305)

### Administrative APIs

- `POST /admin/oauth2/tokens/revoke` - Revoke one access token, sent as `token` in a form body, never in the URL (#360)
- `GET /admin/oauth2/clients` - List registered clients (paged, filtered)
- `POST /admin/oauth2/clients` - Create a client
- `GET /admin/oauth2/clients/{clientId}` - Get specific client
- `PUT /admin/oauth2/clients/{clientId}` - Update a client
- `PUT /admin/oauth2/clients/{clientId}/status` - Suspend, revoke or reactivate a client
- `DELETE /admin/oauth2/clients/{clientId}` - Delete client
- `DELETE /admin/oauth2/clients/{clientId}/tokens` - Revoke all client tokens

The client API is one controller since #344 (it was `/api/v1/oauth2/clients`); see
[docs/OAUTH2_CLIENT_MANAGEMENT_API.md](docs/OAUTH2_CLIENT_MANAGEMENT_API.md).

## Dynamic Client Registration

The Authorization Server supports RFC 7591 (OAuth 2.0 Dynamic Client Registration) at
`POST /oauth2/register`, with opaque tokens only (no OIDC/JWK/JWT). A registrant needs a single-use
`client.create` initial access token from the `espi_registrar` client (enabled by setting
`ESPI_REGISTRAR_CLIENT_SECRET`) and may register only a confidential ESPI
Third Party client with `client_secret_basic` and ESPI Function Block scopes, and must name the software and a
notify URI (`thirdPartyNotifyUri`). The response carries a `registration_access_token` (scope `FB=36_40`, 6 hours),
unless `espi.authserver.registration.return-registration-access-token` is `false`. With it, the client reads its
registration at `GET /oauth2/register/{client_id}` (RFC 7592). `PUT` and `DELETE` are not supported yet.

See [DEPLOYMENT_GUIDE.md](DEPLOYMENT_GUIDE.md#dynamic-client-registration-rfc-7591) for the full
procedure and registration policy.

## Testing

```bash
# Run unit tests for this module only
mvn test -pl openespi-authserver

# Run integration tests for this module
mvn verify -pl openespi-authserver

# Run with test coverage
mvn test jacoco:report -pl openespi-authserver

# Run all tests in the monorepo
mvn clean test
```

## Database Schema

The authorization server uses Spring Authorization Server's standard schema with ESPI extensions:

- `oauth2_registered_client` - OAuth2 client registrations
- `oauth2_authorization` - Authorization grants and tokens
- `oauth2_authorization_consent` - User consent records
- `espi_application_info` - ESPI-specific application metadata

## Security Considerations

### Production Checklist

- [ ] Use external database (MySQL/PostgreSQL)
- [ ] Configure proper JWT signing keys
- [ ] Enable HTTPS/TLS
- [ ] Set secure session configuration
- [ ] Configure CORS policies
- [ ] Enable audit logging
- [ ] Set up monitoring and alerting
- [ ] Regular security updates

### JWT Key Management

For production, replace the auto-generated RSA key pair:

```java
@Bean
public JWKSource<SecurityContext> jwkSource() {
    // Load from external keystore
    KeyStore keyStore = KeyStore.getInstance("PKCS12");
    keyStore.load(new FileInputStream("/path/to/keystore.p12"), 
                  keystorePassword.toCharArray());
    // ... configure RSAKey from keystore
}
```

## Integration

### With OpenESPI DataCustodian

The DataCustodian (Resource Server) validates tokens from this Authorization Server:

**ESPI Standard (Opaque Tokens)**:
```yaml
# DataCustodian application.yml
spring:
  security:
    oauth2:
      resourceserver:
        opaque-token:
          introspection-uri: http://localhost:9999/oauth2/introspect
          client-id: datacustodian_resource_server
          client-secret: secret
```

**Experimental (JWT Tokens)**:
```yaml
# DataCustodian application.yml (experimental)
spring:
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: http://localhost:9999
```

### With OpenESPI ThirdParty

ThirdParty applications use this server for OAuth2 flows:

```yaml
# ThirdParty application.yml  
spring:
  security:
    oauth2:
      client:
        registration:
          datacustodian:
            client-id: third_party
            client-secret: secret
            authorization-grant-type: authorization_code
            redirect-uri: http://localhost:9090/oauth/callback
        provider:
          datacustodian:
            authorization-uri: http://localhost:9999/oauth2/authorize
            token-uri: http://localhost:9999/oauth2/token
            jwk-set-uri: http://localhost:9999/oauth2/jwks
```

## Monitoring

### Health Endpoints

- `GET /actuator/health` - Application health
- `GET /actuator/info` - Application information
- `GET /actuator/metrics` - Metrics
- `GET /actuator/env` - Environment properties

### Logging

The server logs at `INFO` by default; keep a deployed server there. At `DEBUG` it writes failure details and grant keys
to the log. To see OAuth2 events on a development machine only:

```yaml
logging:
  level:
    org.springframework.security.oauth2: DEBUG
    org.greenbuttonalliance.espi: DEBUG
```

## Contributing

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Commit your changes (`git commit -m 'Add some amazing feature'`)
4. Push to the branch (`git push origin feature/amazing-feature`)
5. Open a Pull Request

## License

Licensed under the Apache License, Version 2.0. See [LICENSE](LICENSE) for details.

## Green Button Alliance

This project is part of the [Green Button Alliance](https://www.greenbuttonalliance.org/) initiative for standardized energy data access.

For more information about OpenESPI and Green Button:
- [Green Button Alliance](https://www.greenbuttonalliance.org/)
- [OpenESPI Specification](https://www.greenbuttonalliance.org/developers)
- [NAESB REQ.21 Standard](https://www.naesb.org/)