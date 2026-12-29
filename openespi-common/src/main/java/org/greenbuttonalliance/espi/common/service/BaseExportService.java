/*
 *
 *        Copyright (c) 2025-2026 Green Button Alliance, Inc.
 *
 *
 *     Licensed under the Apache License, Version 2.0 (the "License");
 *     you may not use this file except in compliance with the License.
 *     You may obtain a copy of the License at
 *
 *         http://www.apache.org/licenses/LICENSE-2.0
 *
 *     Unless required by applicable law or agreed to in writing, software
 *     distributed under the License is distributed on an "AS IS" BASIS,
 *     WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 *     See the License for the specific language governing permissions and
 *     limitations under the License.
 *
 */

package org.greenbuttonalliance.espi.common.service;

import jakarta.annotation.PostConstruct;
import jakarta.xml.bind.JAXBContext;
import jakarta.xml.bind.JAXBException;
import jakarta.xml.bind.Marshaller;
import jakarta.xml.bind.annotation.XmlRootElement;
import lombok.extern.slf4j.Slf4j;
import org.greenbuttonalliance.espi.common.domain.common.IdentifiedObject;
import org.greenbuttonalliance.espi.common.domain.common.LinkType;
import org.greenbuttonalliance.espi.common.dto.atom.AtomEntryDto;
import org.greenbuttonalliance.espi.common.dto.atom.AtomFeedDto;
import org.greenbuttonalliance.espi.common.dto.atom.LinkDto;
import org.greenbuttonalliance.espi.common.dto.atom.UsageAtomEntryDto;
import org.greenbuttonalliance.espi.common.ids.CustodianIdGenerator;

import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;

/**
 * Abstract base class for domain-specific XML export services.
 * <p>
 * Provides common JAXB marshaller configuration for ESPI XML output with proper
 * namespace handling. Subclasses implement domain-specific JAXBContext initialization
 * to ensure only required namespaces are declared (2 namespace limit for JAXB 3.x).
 * <p>
 * Design rationale:
 * - JAXB 3.x cannot reliably predict default namespace with 3+ schemas
 * - Each subclass registers exactly 2 namespaces: Atom + domain (espi OR cust)
 * - This allows Atom to be the default namespace consistently
 *
 * @see UsageExportService for usage domain (Atom + espi namespaces)
 * @see CustomerExportService for customer domain (Atom + cust namespaces)
 */
@Slf4j
public abstract class BaseExportService {

    /**
     * XML declaration and stylesheet processing instruction for ESPI feeds.
     */
    protected static final String XML_HEADER = """
            <?xml version="1.0" encoding="UTF-8"?>
            <?xml-stylesheet type="text/xsl" href="GreenButtonDataStyleSheet.xslt"?>
            """;

    /** The custodian's id generator: feed ids are v5 in its namespace (#372). */
    private final CustodianIdGenerator ids;

    protected BaseExportService(CustodianIdGenerator ids) {
        this.ids = Objects.requireNonNull(ids, "ids");
    }

    /**
     * Cached JAXBContext for this domain.
     * Initialized once at service startup via @PostConstruct.
     */
    private JAXBContext jaxbContext;

    /**
     * Gets the domain-specific JAXBContext.
     * <p>
     * Subclasses must register exactly 2 namespaces:
     * 1. Atom namespace (http://www.w3.org/2005/Atom)
     * 2. Domain namespace (espi OR cust)
     * <p>
     * Example for usage domain:
     * <pre>
     * return JAXBContext.newInstance(
     *     // Atom classes
     *     UsageAtomEntryDto.class,
     *     LinkDto.class,
     *     // Usage domain classes ONLY
     *     UsagePointDto.class,
     *     MeterReadingDto.class,
     *     // ... (NO customer domain classes)
     * );
     * </pre>
     *
     * @return JAXBContext configured for this domain
     * @throws JAXBException if context creation fails
     */
    protected abstract JAXBContext createJAXBContext() throws JAXBException;

    /**
     * Returns the set of namespaces for this domain.
     * <p>
     * Must return exactly 2 namespaces:
     * - Atom: http://www.w3.org/2005/Atom
     * - Domain: http://naesb.org/espi OR http://naesb.org/espi/customer
     *
     * @return set of 2 namespace URIs
     */
    protected abstract Set<String> getDomainNamespaces();

    /**
     * Initializes the JAXBContext at service startup.
     * This one-time initialization improves performance by avoiding repeated context creation.
     */
    @PostConstruct
    protected void initializeJAXBContext() {
        try {
            this.jaxbContext = createJAXBContext();
            log.info("Initialized JAXBContext for {} with namespaces: {}",
                this.getClass().getSimpleName(), getDomainNamespaces());
        } catch (JAXBException e) {
            log.error("Failed to initialize JAXBContext for {}: {}",
                this.getClass().getSimpleName(), e.getMessage(), e);
            throw new RuntimeException("Failed to initialize export service", e);
        }
    }

    /**
     * Public initialization method for testing purposes.
     * Allows tests to manually initialize the service without Spring context.
     * In production, this is called automatically by @PostConstruct.
     */
    public void init() {
        initializeJAXBContext();
    }

    /**
     * Creates a configured JAXB Marshaller for this domain.
     * <p>
     * Configuration:
     * - Formatted output with proper indentation
     * - UTF-8 encoding
     * - Namespace prefixes defined in package-info.java files (atom:, espi:, cust:)
     * - Only domain namespaces are declared
     * <p>
     * Note: Namespace prefix control is achieved via @XmlSchema declarations in package-info.java
     * files rather than a custom NamespacePrefixMapper. This is simpler and more maintainable.
     *
     * @return configured Marshaller instance
     * @throws JAXBException if marshaller creation fails
     */
    protected Marshaller createMarshaller() throws JAXBException {
        if (jaxbContext == null) {
            throw new IllegalStateException("JAXBContext not initialized. Ensure @PostConstruct was called.");
        }

        Marshaller marshaller = jaxbContext.createMarshaller();

        // Standard JAXB formatting properties
        marshaller.setProperty(Marshaller.JAXB_FORMATTED_OUTPUT, true);
        marshaller.setProperty(Marshaller.JAXB_ENCODING, "UTF-8");
        marshaller.setProperty(Marshaller.JAXB_FRAGMENT, false);

        return marshaller;
    }

    /**
     * Exports a DTO to XML format.
     *
     * @param dto the DTO to export (AtomEntryDto, AtomFeedDto, or ESPI resource DTO)
     * @param stream the output stream to write XML to
     * @throws RuntimeException if marshalling fails
     */
    public void exportDto(Object dto, OutputStream stream) {
        if (dto instanceof Collection<?>) {
            // A bare collection has no XML root element; JAXB fails with an obscure
            // "ImmutableCollections$ListN ... not known to this context" (#247).
            throw new IllegalArgumentException("exportDto cannot marshal a " + dto.getClass().getSimpleName()
                    + "; wrap collections in an Atom feed with exportFeed(...)");
        }
        try {
            Marshaller marshaller = createMarshaller();
            marshaller.marshal(dto, stream);
            log.debug("Successfully exported DTO of type: {}", dto.getClass().getSimpleName());
        } catch (JAXBException e) {
            log.error("Failed to marshal DTO: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to export DTO", e);
        }
    }

    /**
     * Exports a DTO to XML format with XML header.
     * <p>
     * Use this method for feed exports that require the XML declaration
     * and stylesheet processing instruction.
     *
     * @param dto the DTO to export
     * @param stream the output stream to write XML to
     * @throws RuntimeException if export fails
     */
    public void exportDtoWithHeader(Object dto, OutputStream stream) {
        try {
            // Write XML header
            stream.write(XML_HEADER.getBytes(StandardCharsets.UTF_8));

            // Marshal the DTO
            Marshaller marshaller = createMarshaller();
            marshaller.marshal(dto, stream);

            log.debug("Successfully exported DTO with header: {}", dto.getClass().getSimpleName());
        } catch (Exception e) {
            log.error("Failed to export DTO with header: {}", e.getMessage(), e);
            throw new RuntimeException("Failed to export DTO with header", e);
        }
    }

    /**
     * Exports a collection of ESPI resources as an Atom {@code <feed>} (#247).
     *
     * @param feedHref   absolute URL of the feed (its self link, and the source of its UUID v5 id)
     * @param title      feed title
     * @param entities   the resources, in feed order; may be empty (an empty feed is still valid)
     * @param toContent  maps an entity to the ESPI DTO carried in its entry's {@code <content>}
     * @param stream     the output stream to write XML to
     * @param <E>        entity type
     * @see #buildFeed(String, String, List, Function)
     */
    public <E extends IdentifiedObject> void exportFeed(String feedHref, String title, List<E> entities,
                                                         Function<? super E, ?> toContent, OutputStream stream) {
        exportDto(buildFeed(feedHref, title, entities, toContent), stream);
    }

    /**
     * Builds an Atom feed whose entries carry the ESPI resources, per REQ.21:
     * <ul>
     *   <li>feed: {@code urn:uuid} id (UUID v5 of {@code feedHref}), title, updated (now, UTC; an Atom
     *       feed has no published), {@code self} link of type {@code espi-feed/<Resource>}, also when the
     *       feed is empty;</li>
     *   <li>entry: {@code urn:uuid:<entity id>}, title (the entity description, else the resource name),
     *       the entity's published/updated, {@code self} ({@code espi-entry/<Resource>}) and {@code up}
     *       ({@code espi-feed/<Resource>}) links, and the mapped DTO inside {@code <atom:content>}.</li>
     * </ul>
     * Stored self/up links are used when they are absolute URLs; otherwise they are derived from
     * {@code feedHref} ({@code <feedHref>/<id>} and {@code feedHref}).
     * <p>
     * Every link carries {@code rel} and {@code type}, and every entry has {@code self} and {@code up}: the GBA
     * atom.xsd requires them, although RFC 4287 makes them optional. No {@code atom:author} is written
     * (privacy). See {@code docs/ESPI_ATOM_PROFILE.md}.
     */
    public <E extends IdentifiedObject> AtomFeedDto buildFeed(String feedHref, String title, List<E> entities,
                                                              Function<? super E, ?> toContent) {
        Objects.requireNonNull(feedHref, "feedHref");
        List<FeedEntry> entries = new ArrayList<>(entities.size());
        String resource = null;
        for (E entity : entities) {
            FeedEntry entry = feedEntry(feedHref, entity, toContent);
            resource = resource == null ? resourceName(entry.content()) : resource;
            entries.add(entry);
        }
        // An empty feed has no entry to name its resource, so the href's last segment is used (#197).
        return buildFeedOf(feedHref, resource != null ? resource : lastPathSegment(feedHref), title, entries);
    }

    /**
     * One entry of a feed that may mix resource types (e.g. {@code Batch/Subscription}, #279): the
     * resource, the DTO carried in its {@code <atom:content>}, its {@code self} and {@code up} hrefs, and
     * any {@code related} links (with their {@code espi-feed/...} or {@code espi-entry/...} types).
     */
    public record FeedEntry(IdentifiedObject entity, Object content, String selfHref, String upHref,
                            List<LinkDto> related) {

        public FeedEntry {
            Objects.requireNonNull(entity, "entity");
            Objects.requireNonNull(content, "content");
            Objects.requireNonNull(selfHref, "selfHref");
            Objects.requireNonNull(upHref, "upHref");
            related = related == null ? List.of() : List.copyOf(related);
        }
    }

    /**
     * Builds an Atom feed from prepared entries, which may be of different resource types, in the order
     * given. Entries are written as described for {@link #buildFeed(String, String, List, Function)}, with
     * the given hrefs, and each entry's {@code related} links after {@code self} and {@code up}.
     *
     * @param feedHref     absolute URL of the feed (its self link, and the source of its UUID v5 id)
     * @param feedResource the resource named in the feed's self link type ({@code espi-feed/<feedResource>}),
     *                     given explicitly so an empty feed is typed correctly whatever its href ends in
     * @param title        feed title
     * @param feedEntries  the entries, in feed order; may be empty
     */
    public AtomFeedDto buildFeedOf(String feedHref, String feedResource, String title, List<FeedEntry> feedEntries) {
        Objects.requireNonNull(feedHref, "feedHref");
        Objects.requireNonNull(feedResource, "feedResource");
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS);

        List<AtomEntryDto> entries = new ArrayList<>(feedEntries.size());
        for (FeedEntry feedEntry : feedEntries) {
            entries.add(buildEntry(feedEntry, now));
        }

        AtomFeedDto feed = new AtomFeedDto();
        feed.setId("urn:uuid:" + ids.feedId(feedHref));
        feed.setTitle(title);
        feed.setUpdated(now);
        // atom.xsd requires a type on every link.
        feed.setLinks(List.of(new LinkDto("self", feedHref, linkTypePrefix() + "-feed/" + feedResource)));
        feed.setEntries(entries);
        return feed;
    }

    /**
     * Builds one Atom {@code <entry>} for a resource read on its own, with the same id, title, dates and
     * {@code self}, {@code up} and {@code related} links it has in a feed
     * ({@link #buildFeedOf(String, String, String, List)}).
     */
    public AtomEntryDto buildEntry(FeedEntry feedEntry) {
        return buildEntry(feedEntry, OffsetDateTime.now(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS));
    }

    /**
     * Builds the Atom {@code <entry>} of one resource of the feed at {@code feedHref}, read on its own at
     * {@code feedHref/{id}}: the same entry, with the same {@code self} and {@code up} links, as
     * {@link #buildFeed(String, String, List, Function)} writes for it.
     */
    public <E extends IdentifiedObject> AtomEntryDto buildEntry(String feedHref, E entity,
                                                                Function<? super E, ?> toContent) {
        return buildEntry(feedEntry(Objects.requireNonNull(feedHref, "feedHref"), entity, toContent));
    }

    /**
     * The entry {@link #buildFeed(String, String, List, Function)} writes for a resource of the feed at
     * {@code feedHref}, to place in a feed of mixed resources ({@link #buildFeedOf(String, String, String, List)}).
     */
    public <E extends IdentifiedObject> FeedEntry feedEntryOf(String feedHref, E entity,
                                                              Function<? super E, ?> toContent) {
        return feedEntry(Objects.requireNonNull(feedHref, "feedHref"), entity, toContent);
    }

    /** A resource's entry in the feed at {@code feedHref}: stored self/up links if absolute, else derived. */
    private static <E extends IdentifiedObject> FeedEntry feedEntry(String feedHref, E entity,
                                                                    Function<? super E, ?> toContent) {
        return new FeedEntry(entity, toContent.apply(entity),
                href(entity.getSelfLink(), feedHref + "/" + entity.getId()),
                href(entity.getUpLink(), feedHref), List.of());
    }

    private AtomEntryDto buildEntry(FeedEntry feedEntry, OffsetDateTime now) {
        IdentifiedObject entity = feedEntry.entity();
        String entryResource = resourceName(feedEntry.content());
        List<LinkDto> links = new ArrayList<>(2 + feedEntry.related().size());
        links.add(new LinkDto("self", feedEntry.selfHref(), linkTypePrefix() + "-entry/" + entryResource));
        links.add(new LinkDto("up", feedEntry.upHref(), linkTypePrefix() + "-feed/" + entryResource));
        links.addAll(feedEntry.related());
        String entryTitle = entity.getDescription() != null && !entity.getDescription().isBlank()
                ? entity.getDescription() : entryResource;
        return newEntry("urn:uuid:" + entity.getId(), entryTitle,
                utc(entity.getPublished(), entity.getCreated(), now),
                utc(entity.getUpdated(), entity.getCreated(), now),
                List.copyOf(links), feedEntry.content());
    }

    /**
     * The prefix of the {@code self} and {@code up} link types this exporter writes ({@code <prefix>-entry/<Resource>},
     * {@code <prefix>-feed/<Resource>}): {@code espi} for usage resources; customer-domain exporters override it with
     * {@code cust}, the GBA CMD model's and certified data's type for customer resources ({@code cust-entry/Customer}).
     */
    protected String linkTypePrefix() {
        return "espi";
    }

    /**
     * Creates the Atom entry for one resource. Usage-domain exporters use {@link UsageAtomEntryDto};
     * customer-domain exporters override this to return {@code CustomerAtomEntryDto}, so the entry type
     * matches the one registered in their JAXBContext.
     */
    protected AtomEntryDto newEntry(String id, String title, OffsetDateTime published, OffsetDateTime updated,
                                    List<LinkDto> links, Object content) {
        return new UsageAtomEntryDto(id, title, published, updated, links, content);
    }

    /** The last path segment of a feed href ({@code .../resource/UsagePoint?x=1} gives {@code UsagePoint}). */
    static String lastPathSegment(String href) {
        String path = href.replaceFirst("[?#].*$", "").replaceFirst("/+$", "");
        return path.substring(path.lastIndexOf('/') + 1);
    }

    /** The ESPI resource name: the DTO's {@code @XmlRootElement} name, else its class name without "Dto". */
    static String resourceName(Object content) {
        XmlRootElement root = content.getClass().getAnnotation(XmlRootElement.class);
        if (root != null && !root.name().isBlank() && !"##default".equals(root.name())) {
            return root.name();
        }
        String simple = content.getClass().getSimpleName();
        return simple.endsWith("Dto") ? simple.substring(0, simple.length() - 3) : simple;
    }

    /**
     * A stored link is used only when it is an absolute http(s) URL. Default links generated by
     * {@link IdentifiedObject#ensureSelfLink()} are host- and context-less paths, and older rows may hold
     * {@code href="self"} (swapped arguments, fixed in #247), so those fall back to the derived href.
     */
    private static String href(LinkType link, String fallback) {
        String href = link != null ? link.getHref() : null;
        return href != null && (href.startsWith("https://") || href.startsWith("http://")) ? href : fallback;
    }

    private static OffsetDateTime utc(LocalDateTime value, LocalDateTime fallback, OffsetDateTime now) {
        LocalDateTime chosen = value != null ? value : fallback;
        return chosen != null ? chosen.atOffset(ZoneOffset.UTC).truncatedTo(ChronoUnit.SECONDS) : now;
    }
}
