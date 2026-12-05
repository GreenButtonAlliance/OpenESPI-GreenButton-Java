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

import org.greenbuttonalliance.espi.common.dto.atom.AtomFeedDto;

import java.io.OutputStream;

/**
 * Modern DTO-based export service using JAXB marshalling.
 * <p>
 * Exports DTOs and Atom feeds in Green Button XML format. Feeds and entries themselves, with their ids, are built
 * by the export services ({@code BaseExportService}, #372).
 */
public interface DtoExportService {

    /**
     * Exports any DTO as XML.
     * 
     * @param dto the DTO to export
     * @param stream output stream for XML
     */
    void exportDto(Object dto, OutputStream stream);

    void exportAtomFeed(AtomFeedDto atomFeedDto, OutputStream stream);
}