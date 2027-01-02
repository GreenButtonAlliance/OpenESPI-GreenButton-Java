# OpenESPI GreenButton Java

> [!WARNING]
> **Pre-release: not for production use.** This repository is under active development and has
> not had its first release. The customer authorization flow is incomplete, and known security
> issues are being fixed under private advisories. Do not deploy it with real customer data. To
> report a vulnerability, see [SECURITY.md](./SECURITY.md); please do not open a public issue.

Monorepo implementation of the NAESB Energy Services Provider Interface (ESPI) specification (REQ.21 v4.1) for Green Button energy data standards.

## 🚀 Quick Start

```bash
# Clone the monorepo
git clone https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java.git
cd OpenESPI-GreenButton-Java

# Build all modules (Java 25 + Jakarta EE throughout)
mvn clean install

# Run the Spring Boot applications (H2, no external database: add -Dspring-boot.run.profiles=local)
cd openespi-datacustodian && mvn spring-boot:run
cd openespi-authserver && mvn spring-boot:run
```

## 📦 Modules

All modules build with Java 25, Jakarta EE 11 and Spring Boot 4.1. Status is tracked in the
[CANONICAL BUILD PLAN epic (#119)](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/issues/119).

| Module | Description | Status |
|--------|-------------|--------|
| **openespi-handoff** | Signed AS↔DC customer-flow handoff codec | Pre-release |
| **openespi-common** | Shared ESPI domain model, DTOs, mappers, services | Pre-release |
| **openespi-datacustodian** | ESPI resource server (opaque-token introspection) | Pre-release: GET API only; write endpoints deferred |
| **openespi-authserver** | OAuth2 authorization server | Pre-release: delegated customer flow incomplete (#232) |
| **openespi-thirdparty** | ESPI third-party client | Pre-release: data import not implemented (#89) |

## 🏗️ Architecture

```
┌─────────────────┐    ┌─────────────────┐    ┌─────────────────┐
│   Third Party   │───▶│ Authorization   │───▶│ Data Custodian  │
│(Java 25+Jakarta)│    │ Server (SB 4.0) │    │ Server (SB 4.0) │
└─────────────────┘    └─────────────────┘    └─────────────────┘
         │                                              │
         │                                              │
         └──────────────────────────────────────────────┘
                                 ▼
                    ┌─────────────────┐
                    │ OpenESPI Common │
                    │(Spring Boot 4.0)│
                    └─────────────────┘
```

**Module Dependencies:**
- **openespi-handoff**: Infrastructure-only handoff codec (no ESPI domain types)
- **openespi-common**: Foundation library (no dependencies on other modules)
- **openespi-datacustodian**: Depends on openespi-common and openespi-handoff
- **openespi-authserver**: Depends on openespi-handoff only (**no** dependency on openespi-common)
- **openespi-thirdparty**: Depends on openespi-common

## ✨ Migration Achievements

**All modules now support:**
- ✅ **Java 25** - Modern JVM with performance improvements
- ✅ **Jakarta EE 11+** - Modern enterprise Java APIs
- ✅ **Consistent build system** - Maven 3.9+ throughout

**Spring Boot 4.0 modules:**
- ✅ **openespi-common** - Foundation library
- ✅ **openespi-datacustodian** - Resource server
- ✅ **openespi-authserver** - Authorization server

**Partially migrated:**
- ⚠️ **openespi-thirdparty** - Java 25 + Jakarta ready, Spring Boot migration in progress

## 🛠️ Development

### All Modules (Recommended)
```bash
# Build everything - all modules are Java 25 compatible
mvn clean install

# Test specific module
mvn test -pl openespi-datacustodian -am
```

### Spring Boot 4.0 Only
```bash
# Build only fully-migrated modules
mvn clean install -Pspring-boot-only
```

### Module-Specific Development
```bash
# Work on Common module
cd openespi-common
mvn clean test
mvn spring-boot:run

# Work on DataCustodian
cd openespi-datacustodian
mvn clean test -am  # Test with dependencies
mvn spring-boot:run

# Work on AuthServer
cd openespi-authserver
mvn clean test -am
mvn spring-boot:run
```

## 📋 ThirdParty Migration Status

The ThirdParty module preserves important migration work from the main branch:

**✅ Completed (from main branch):**
- Java 1.7 → Java 25 upgrade
- javax.servlet → jakarta.servlet migration  
- JSP/JSTL Jakarta compatibility
- Modern Maven toolchain

**📝 Next Steps:**
- Spring Framework → Spring Boot 4.0 migration
- OAuth2 client modernization
- Configuration externalization

## 🧪 Testing

### Unit Tests
```bash
# Test all modules
mvn test

# Test specific module
mvn test -pl openespi-common
```

### Integration Tests with TestContainers

**Prerequisites:**
- A reachable Docker daemon (any of the following works):
  - Docker Desktop on Windows (WSL2 backend) or macOS
  - Docker Engine in WSL2 (without Docker Desktop)
  - Docker Engine native on Linux
  - Rancher Desktop or Podman with Docker socket compatibility
- Minimum 4GB RAM allocated to Docker
- TestContainers auto-detects the Docker socket — no project configuration required

> **Note for WSL2 users running Docker Engine without Docker Desktop:** make sure the daemon is running (`sudo systemctl start docker`) and your user is in the `docker` group (`sudo usermod -aG docker $USER`, then re-login). If `dockerd` fails to start, check `/etc/docker/daemon.json` for a `hosts` entry that conflicts with the systemd unit's `-H fd://` flag.

**Quick Start:**
```bash
# Verify Docker is reachable (any setup above)
docker --version && docker ps

# Run all openespi-common tests, including the Testcontainers ones (H2, MySQL, PostgreSQL)
mvn verify -pl openespi-common -am

# Run specific database tests
mvn test -Dtest=ComplexRelationshipMySQLIntegrationTest -pl openespi-common
mvn test -Dtest=ComplexRelationshipPostgreSQLIntegrationTest -pl openespi-common

# Authorization Server: full suite, unit + Testcontainers (MySQL) integration tests (same as CI)
mvn verify -pl openespi-authserver -am
```

CI, release and versioning: see [`.github/CI_CD_SETUP.md`](.github/CI_CD_SETUP.md) and [`RELEASING.md`](RELEASING.md).

**What Gets Tested:**
- ✅ **H2**: In-memory database with vendor-neutral migrations
- ✅ **MySQL 8.0**: TestContainers with BLOB column types
- ✅ **PostgreSQL 15**: TestContainers with BYTEA column types
- ✅ **Flyway Migrations**: Vendor-specific migration paths
- ✅ **JPA Relationships**: Complex entity hierarchies
- ✅ **Transaction Boundaries**: Data consistency across transactions
- ✅ **Bulk Operations**: saveAll, deleteAll operations

**TestContainers Configuration:**
- MySQL container: `mysql:8.0`
- PostgreSQL container: `postgres:15-alpine`
- Container reuse enabled for faster test execution
- Automatic cleanup after tests complete

**Troubleshooting:**
```bash
# If containers fail to start
docker system prune  # Clean up Docker cache
docker pull mysql:8.0
docker pull postgres:15-alpine

# View running containers during tests
docker ps

# Check container logs
docker logs <container_id>
```

## 🗄️ Database Migrations

### Vendor-Specific Migration Structure

The project uses Flyway with a vendor-specific migration strategy to support H2, MySQL, and PostgreSQL:

```
openespi-common/src/main/resources/db/
├── migration/
│   ├── V1__Create_Base_Tables.sql           # Vendor-neutral base tables
│   └── V3__Create_additiional_Base_Tables.sql  # Additional shared tables
└── vendor/
    ├── h2/                                  # (Future: H2-specific migrations)
    ├── mysql/                               # (Future: MySQL-specific migrations)
    └── postgres/                            # (Future: PostgreSQL-specific migrations)
```

**Current Implementation:**
- All migrations are currently in the base `db/migration` directory
- Tables use vendor-neutral SQL syntax compatible with all three databases
- Future enhancements will move vendor-specific tables to `/vendor/{database}/` paths

**Migration Locations by Profile:**
- `test` (H2): `classpath:db/migration`
- `test-mysql`: `classpath:db/migration,classpath:db/vendor/mysql`
- `test-postgresql`: `classpath:db/migration,classpath:db/vendor/postgres`
- `dev-mysql`: `classpath:db/migration,classpath:db/vendor/mysql`
- `dev-postgresql`: `classpath:db/migration,classpath:db/vendor/postgres`

**Vendor-Specific Column Types:**
| Type | H2 | MySQL | PostgreSQL |
|------|------|-------|------------|
| Binary Data | `BINARY` | `BLOB` | `BYTEA` |
| UUID | `UUID` | `CHAR(36)` | `UUID` |
| Timestamps | `TIMESTAMP` | `DATETIME` | `TIMESTAMP` |

**Running Migrations:**
```bash
# Migrations run automatically on application startup
mvn spring-boot:run

# Test migrations with specific database
mvn test -Dtest=ComplexRelationshipMySQLIntegrationTest
mvn test -Dtest=ComplexRelationshipPostgreSQLIntegrationTest

# Validate migration status
mvn flyway:info -pl openespi-common
```

## 🚀 Deployment

There is no release yet; see the warning at the top. The three applications are executable
Spring Boot JARs (Thymeleaf views, embedded Tomcat). Each exposes `/actuator/health` (with
`liveness` and `readiness` groups) for orchestrators; other actuator endpoints require an admin
access token.

### Resource ids (required settings)
The Data Custodian and the Third Party refuse to start without `ESPI_IDS_CUSTODIAN_DOMAIN` (a bare host
name, such as `datacustodian.example.com`) and `ESPI_IDS_NAME_SECRET` (at least 32 characters). Every ESPI
resource id is a UUID v5 built from them and a business key (#368, #372). **Both are permanent once ids
are published:** changing either changes every id, so a Third Party would see every resource as new. Keep
the secret in a secrets store and never rotate it.

### Field encryption key (required setting)
The Data Custodian and the Third Party also refuse to start without `ESPI_FIELD_ENCRYPTION_KEY` (32 random bytes in
Base64, for example `openssl rand -base64 32`). Give each its own key. It encrypts what the application stores in its
own database: at the Data Custodian a Third Party's client secret and registration access token, and the tokens of an
Authorization; at the Third Party the access and refresh tokens it received (#453), so that a copy of its database or a
backup does not hand out working tokens. The tokens themselves stay opaque and are sent unchanged. Keep the key in a
secrets store: values stored under a lost or changed key cannot be read back, and neither application starts with a
key that reads none of its stored secrets.

**If an application refuses to start because the key decrypts none of the stored secrets**, its log says for each
column how many values are stored and how many look encrypted (never a value):

| The log says | Likely cause | What to do |
|---|---|---|
| All look encrypted | Another key; with only one or two values, perhaps damage | Set the key they were encrypted with |
| None look encrypted | Stored as readable text, as in a Third Party database from before #453, or damaged | Recover as below |
| Some look encrypted | Damaged or only partly encrypted data, or another key | Try the former key, then recover as below |

It is a hint, not proof: readable text made only of letters and digits can look encrypted too. To recover when the key is
lost, or the stored values are damaged or readable:

- **Third Party:** stop it, back up its database and clear the tokens it cannot read. Each customer's page then offers
  "Authorize again", and the administrator gets a new client access token.

  ```sql
  -- Third Party database only. Every customer has to authorize again.
  UPDATE authorizations
     SET status = 'REVOKED', access_token = NULL, refresh_token = NULL, code = NULL
   WHERE COALESCE(access_token, refresh_token, code) IS NOT NULL;
  ```

  When only one customer's token is damaged, the Third Party starts, but that customer's pages fail. Clear only theirs:

  ```sql
  UPDATE authorizations
     SET status = 'REVOKED', access_token = NULL, refresh_token = NULL, code = NULL
   WHERE COALESCE(access_token, refresh_token, code) IS NOT NULL
     AND retail_customer_id = (SELECT id FROM retail_customers WHERE username = '{username}');
  ```

- **Data Custodian:** do not run these statements there. It keeps the only readable copy of each Third Party's client
  secret (the Authorization Server has a hash), so restore the key from your secrets store.

The Data Custodian also requires `ESPI_DATACUSTODIAN_ID`, the `dataCustodianId` it publishes (2 to 64 characters, not a
secret).

### Where notifications may be sent
A Third Party chooses the address the Data Custodian notifies, so the Data Custodian sends a notification only to an
outside address: loopback, private, link-local and other special-purpose addresses are refused, the AWS metadata
addresses among them, and redirects are not followed (#456). To notify a Third Party inside your network, list its
network in `ESPI_DATACUSTODIAN_NOTIFICATION_ALLOWED_NETWORKS`, a comma-separated list of IP addresses or CIDR blocks
such as `10.20.30.0/24` (empty by default). List as little as possible: every Third Party can then reach every port of the
listed addresses. The Data Custodian refuses to start on an incomplete entry, a host name or a `/0` block.

- Notifications connect directly and ignore the JVM's proxy settings. Where outgoing traffic is allowed only through
  a proxy, they fail.
- On an IPv6-only network with NAT64, a Third Party that has only an IPv4 address cannot be notified.
- A public address of one of your own systems is not internal to this check. Limit the server's outgoing traffic too.
- On Azure, the platform's own endpoint `168.63.129.16` is in the public address range, so this check does not refuse
  it. Block it for the application in the server's outgoing rules.

**On AWS EC2:**
- Leave the setting empty. Listing the instance's own private address would open every port on it to every Third Party.
- Require IMDSv2 (`HttpTokens=required`) with a hop limit of 1, and give the instance role only the rights it needs.
  The check refuses the metadata addresses, but security groups do not filter metadata traffic, so they are no second
  layer for it.
- Allow outgoing traffic only on the ports the applications use.
- Use public host names. Inside a VPC, an instance's `ec2-...amazonaws.com` name resolves to its private address, and
  a Route 53 private zone can do the same to any name; a notification to such a name is refused.

### Container images
```bash
# OCI image via Cloud Native Buildpacks (what the release workflow uses for the Data Custodian)
mvn spring-boot:build-image -DskipTests -pl openespi-datacustodian

# The Authorization Server also has a Dockerfile
cd openespi-authserver && docker build -t openespi-authserver .
```

Releasing is described in [RELEASING.md](./RELEASING.md) and CI in
[.github/CI_CD_SETUP.md](./.github/CI_CD_SETUP.md).

## 🌿 Branch Structure

This monorepo was created by consolidating separate repositories:

### Original Sources
- **openespi-common**: From OpenESPI-Common-java (main branch)
- **openespi-datacustodian**: From OpenESPI-DataCustodian-java (main branch)
- **openespi-authserver**: From OpenESPI-AuthorizationServer-java (main branch)
- **openespi-thirdparty**: From OpenESPI-ThirdParty-java (main branch)

All original commit history has been preserved using git subtree.

## 📚 Documentation

- [CANONICAL BUILD PLAN (#119)](https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/issues/119) - status and roadmap
- [CI/CD setup](./.github/CI_CD_SETUP.md) and [Releasing](./RELEASING.md)
- [openespi-handoff](./openespi-handoff/README.md) - AS↔DC signed-handoff contract
- [Authorization Server deployment guide](./openespi-authserver/DEPLOYMENT_GUIDE.md)
- [Contributing guidelines](./openespi-common/CONTRIBUTING.md)
- [Green Button API documentation](https://greenbuttonalliance.github.io/OpenESPI-GreenButton-API-Documentation/)
- [Security policy](./SECURITY.md)

## 🤝 Contributing

1. Fork the repository
2. Create a feature branch (`git checkout -b feature/amazing-feature`)
3. Make your changes in the appropriate module
4. Test your changes (`mvn test -pl <module> -am`)
5. Commit your changes (`git commit -m 'Add amazing feature'`)
6. Push to the branch (`git push origin feature/amazing-feature`)
7. Open a Pull Request

### Development Guidelines
- Follow existing code style in each module
- Write tests for new functionality
- Update documentation as needed
- Ensure CI/CD pipelines pass

## 📄 License

Licensed under the Apache License 2.0. See [LICENSE](./LICENSE) for details.

## 📧 Contact

- **Green Button Alliance**: https://www.greenbuttonalliance.org
- **Issues**: https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/issues
- **Discussions**: https://github.com/GreenButtonAlliance/OpenESPI-GreenButton-Java/discussions

---

**Migration Strategy:** All modules use `main` branches to preserve maximum migration work and ensure Java 25 + Jakarta EE consistency across the ecosystem.

**Built with ❤️ by the Green Button Alliance community**