---
paths:
  - "**/domain/**/*.java"
  - "**/dto/**/*.java"
  - "**/mapper/**/*.java"
---

# Entities, DTOs and mappers

## DTO and Mapping Layer
The project uses MapStruct for entity-to-DTO mappings:
- **DTOs**: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/dto/`
- **Mappers**: `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/mapper/`

DTOs mirror ESPI XML schema structure and are used exclusively for XML representations. JSON is only used by openespi-authserver for OAuth2 operations.

ServiceSupplier has an entity, DTO, and mapper but no repository or service yet.

## JAXB Annotation Guidelines
**CRITICAL: JAXB annotations MUST only be applied to DTO classes, NEVER to entity or embeddable classes.**

- **Entity/Embeddable Classes** (`domain/` packages):
  - Use JPA annotations only: `@Entity`, `@Table`, `@Column`, `@Embeddable`, etc.
  - **ABSOLUTELY NO JAXB annotations**: Do not use `@XmlType`, `@XmlAccessorType`, `@XmlElement`, `@XmlRootElement`
  - Purpose: JPA persistence layer only

- **DTO Classes** (`dto/` packages):
  - Use JAXB annotations: `@XmlType`, `@XmlAccessorType`, `@XmlElement`, `@XmlRootElement`
  - NO JPA annotations
  - Purpose: XML marshalling/unmarshalling only

**If an embeddable class needs XML serialization but has no DTO:** Create a corresponding DTO class rather than adding JAXB annotations to the embeddable. This rule has NO exceptions.

**Rationale:** When both entity and DTO classes have JAXB annotations with the same XML type name and namespace, JAXB throws `IllegalAnnotationsException` due to duplicate type definitions when both are loaded in the same context. This strict separation ensures:
1. Clean architecture (persistence vs. presentation layers)
2. No JAXB namespace conflicts
3. Entities can be refactored without affecting XML schema
4. DTOs can be optimized for XML without affecting database schema

## JPA Mapping Guidelines
- All entities use `@Id` with `UUID` type, not `Long`
- Use `@JoinColumn` for foreign keys with explicit `name` attribute
- Avoid `@Where` annotation conflicts with `@JoinColumn` on the same field
- Be careful with `@ElementCollection` and `@CollectionTable` for embedded collections
- Phone numbers and addresses are embedded collections using `@ElementCollection`
- **toString() method sequencing**: Entity toString() methods MUST follow the exact database field sequence from Flyway migration scripts. Standard sequence is: id, description, created, updated, published, upLink, selfLink, [type-specific fields in database column order], relatedLinks (if present as last field). Always verify toString() matches the CREATE TABLE statement column order.

## Adding a New ESPI Entity
1. Entity in `openespi-common/src/main/java/org/greenbuttonalliance/espi/common/domain/usage/` (or `/customer/`), extending `IdentifiedObject`, with JPA annotations only
2. Repository in `repositories/`; service interface and implementation in `service/` and `service/impl/`
3. DTO in `dto/` (JAXB annotations only) and a MapStruct mapper in `mapper/`
4. Flyway migration (see `.claude/rules/flyway.md`), with `toString()` in its column order
5. Its id built by `CustodianIdGenerator` (CLAUDE.md "Resource ids")
6. Unit and integration tests
