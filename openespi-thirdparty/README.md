[![CircleCI](https://circleci.com/gh/GreenButtonAlliance/OpenESPI-ThirdParty-java/tree/master.svg?style=svg)](https://circleci.com/gh/GreenButtonAlliance/OpenESPI-ThirdParty-java/tree/master)
[![Quality Gate Status](https://sonarcloud.io/api/project_badges/measure?project=GreenButtonAlliance_OpenESPI-ThirdParty-java&metric=alert_status)](https://sonarcloud.io/dashboard?id=GreenButtonAlliance_OpenESPI-ThirdParty-java)


# OpenESPI-ThirdParty -- Archived January 29, 2024

NOTE: This repository has been archived and is no longer being maintained. The code is preserved here for historical 
reference and access to the code base.

The Open Energy Services Provider Interface (ESPI) Third Party Repository Providing implementations of the interface used to provide energy usage information to retail customers.

An operational sandbox with these services operating may be found at:
<a href="https://sandbox.greenbuttonalliance.org:8443/ThirdParty">Green Button Alliance Third Party Sandbox</a>

## Setup

Note: You need to download and install [OpenESPI-Common-Java](https://github.com/GreenButtonAlliance/OpenESPI-Common-java) into your local Maven repository to build this project.

First clone the project from github:

```bash
git clone https://github.com/GreenButtonAlliance/OpenESPI-ThirdParty-java.git
cd OpenESPI-ThirdParty-java/
```

Build and start tomcat7 using maven (note: you must have first built the OpenESPI-Common-java jar):

```bash
mvn tomcat7:run
```

Now the application should be available at [http://localhost:9000/](http://localhost:9000/).


## Building and running (monorepo)
```bash
# From the repository root: build the Third Party and the modules it depends on
mvn clean install -pl openespi-thirdparty -am

# Run it. The Spring profile is chosen at run time with -Dspring-boot.run.profiles or SPRING_PROFILES_ACTIVE,
# not with mvn -P (one passed in -Dspring-boot.run.arguments or jvmArguments is overridden by, or added to, the default):
cd openespi-thirdparty
mvn spring-boot:run                                          # local (the spring-boot:run default): in-memory H2, no database server
mvn spring-boot:run -Dspring-boot.run.profiles=dev-mysql      # MySQL on localhost:3306 (database thirdparty, user espi)
mvn spring-boot:run -Dspring-boot.run.profiles=dev-postgresql # PostgreSQL on localhost:5432 (database thirdparty, user espi)
```

A packaged jar has no default profile (#368): start it with `SPRING_PROFILES_ACTIVE` (or `--spring.profiles.active`),
or it refuses to start rather than run a dev profile with the committed dev id secret.

Outside the dev profiles it also refuses to start without `ESPI_FIELD_ENCRYPTION_KEY` (`openssl rand -base64 32`), the
Third Party's own key for the access and refresh tokens in its database (#453); see "Field encryption key" in the root
README, also for what to do when the Third Party refuses to start because the key reads none of the stored tokens. That
happens once with a `dev-mysql` or `dev-postgresql` database from before #453, which holds readable tokens: drop and
recreate it as shown below.

In every profile Flyway creates the schema from the openespi-common scripts (`db/migration` plus
`db/vendor/{h2,mysql,postgres}`), and Hibernate only validates it (`ddl-auto: validate`).

**Existing MySQL or PostgreSQL database from before #267:** Hibernate built it, so Flyway refuses it
(or fails on V1's tables). Drop and recreate it once, then start the Third Party:

```bash
# MySQL (the espi user's grants on thirdparty.* survive the drop)
mysql -u root -p -e "DROP DATABASE IF EXISTS thirdparty; CREATE DATABASE thirdparty;"
# PostgreSQL
dropdb --if-exists thirdparty; createdb -O espi thirdparty
```

The `local` profile listens on `127.0.0.1` only: it seeds published DEV ONLY accounts (`admin`/`admin`,
`customer`/`customer`) and enables the H2 console. To reach the Third Party from another machine or
from outside a container, use `dev-mysql` or `dev-postgresql`.

## PKCE: supported, not required by ESPI

**The Third Party supports and uses PKCE (RFC 7636), which the ESPI standard (NAESB REQ.21 v4.1) does not
require.** REQ.21 never mentions PKCE. Its User Authorization section, REQ.21.6.1.2, calls for "OAuth 2.0, as
documented in IETF RFC 6749, and applicable IETF RFC updates". RFC 9700 (the OAuth 2.0 Security Best Current
Practice) updates RFC 6749, and its section 2.1.1 recommends PKCE for confidential clients such as this one.

How the Third Party uses it (#274):

- **Authorization request:** every request to a Data Custodian sends an S256 `code_challenge`; this is Spring
  Security 7's default.
- **Code exchange:** the token request sends the matching `code_verifier`.
- **Data Custodian side:** `openespi-authserver` carries the challenge through the Data Custodian's consent and
  checks the verifier.
- **Other Data Custodians:** one whose authorization server does not support PKCE should ignore the extra parameters,
  as RFC 6749 section 3.1 requires for unrecognized request parameters. One that supports it enforces it.
- **Deploy with a matching authorization server:** an authorization server that supports PKCE but loses the
  challenge before it issues the code refuses the `code_verifier` (RFC 9700 treats it as a downgrade), and every
  customer authorization then fails at the callback. `openespi-authserver` from before #274 did this, so upgrade
  the Data Custodian's authorization server together with the Third Party.


## IDE Setup

### Eclipse Setup

Open Eclipse and import a Maven project (File > Import... > Maven > Existing Maven Projects).

### Spring Tool Suite Setup

Open Spring Tool Suite and import a Maven project (File > Import... > Maven > Existing Maven Projects).

To Run from within STS:

right click on project and select RunOnServer


To run the DC and/or the TP:

do a maven build and install accordingly. Then the WAR files will be in the right position.

To Start server:

```bash
sudo /home/bitnami/springsource/vfabric-tc-server-developer-2.9.3.RELEASE/base-instance/bin/tcruntime-ctl.sh start
```
To Stop server:

```bash
sudo /home/bitnami/springsource/vfabric-tc-server-developer-2.9.3.RELEASE/base-instance/bin/tcruntime-ctl.sh stop
```

### IntelliJ Setup

Open IntelliJ and open the project (File > Open...).

## Testing

### Unit Tests

To run all Unit tests:

```bash
mvn test
```

Run a single test class:

```bash
mvn -Dtest=<TestClassName> test
mvn -Dtest=HomeControllerTests test
```

Run a single test in a single class:

```bash
mvn -Dtest=<TestClassName>#<testMethodName> testMethodName
mvn -Dtest=HomeControllerTests#index_whenNotLoggedIn_displaysHomeView test
```

### Cucumber Features

To run all Cucumber features:

```bash
mvn verify
```

