/**
 * Copyright (c) 2022 TerraFrame, Inc. All rights reserved.
 *
 * This file is part of Geoprism Registry(tm).
 *
 * Geoprism Registry(tm) is free software: you can redistribute it and/or modify
 * it under the terms of the GNU Lesser General Public License as
 * published by the Free Software Foundation, either version 3 of the
 * License, or (at your option) any later version.
 *
 * Geoprism Registry(tm) is distributed in the hope that it will be useful, but
 * WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU Lesser General Public License for more details.
 *
 * You should have received a copy of the GNU Lesser General Public
 * License along with Geoprism Registry(tm).  If not, see <http://www.gnu.org/licenses/>.
 */
package net.geoprism.registry.service.business;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;

import org.apache.commons.io.FileUtils;
import org.commongeoregistry.adapter.dataaccess.GeoObjectOverTime;
import org.commongeoregistry.adapter.dataaccess.LocalizedValue;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.stream.JsonWriter;
import com.runwaysdk.business.graph.GraphQuery;
import com.runwaysdk.dataaccess.MdVertexDAOIF;
import com.runwaysdk.dataaccess.ProgrammingErrorException;
import com.runwaysdk.dataaccess.cache.ObjectCache;
import com.runwaysdk.query.OIterator;
import com.runwaysdk.query.QueryFactory;
import com.runwaysdk.system.metadata.MdEdge;

import net.geoprism.GeoprismUser;
import net.geoprism.GeoprismUserQuery;
import net.geoprism.registry.GeoRegistryUtil;
import net.geoprism.registry.ListType;
import net.geoprism.registry.ListTypeQuery;
import net.geoprism.registry.UserInfo;
import net.geoprism.registry.graph.BusinessEdgeType;
import net.geoprism.registry.graph.BusinessType;
import net.geoprism.registry.graph.ConceptClass;
import net.geoprism.registry.graph.ConceptEdgeType;
import net.geoprism.registry.graph.DirectedAcyclicGraphType;
import net.geoprism.registry.graph.UndirectedGraphType;
import net.geoprism.registry.graph.transition.Transition;
import net.geoprism.registry.graph.transition.TransitionEvent;
import net.geoprism.registry.model.BusinessObject;
import net.geoprism.registry.model.ConceptObject;
import net.geoprism.registry.model.ServerGeoObjectIF;
import net.geoprism.registry.model.DataSourceDTO;
import net.geoprism.registry.model.ServerGeoObjectType;
import net.geoprism.registry.model.SourceAuthorityDTO;
import net.geoprism.registry.model.ServerHierarchyType;
import net.geoprism.registry.model.ServerOrganization;
import net.geoprism.registry.query.graph.BasicVertexQuery;
import net.geoprism.registry.view.ObjectOverTimeDTO;
import net.geoprism.registry.view.Page;
import net.geoprism.registry.xml.XMLExporter;

@Service
public class BulkExportService implements BulkExportServiceIF
{
  /**
   * Folders of the concept (classification term) data, written with the
   * METADATA section
   */
  public static final String                        CONCEPT_OBJECTS_FOLDER = "concept-objects";

  public static final String                        CONCEPT_EDGES_FOLDER   = "concept-edges";

  /**
   * DATA_SOURCES section
   */
  public static final String                        DATA_SOURCES_FOLDER    = "data-sources";

  public static final String                        AUTHORITIES_FILE       = "source-authorities.json";

  public static final String                        DATA_SOURCES_FILE      = "data-sources.json";

  @Autowired
  private BusinessTypeBusinessServiceIF             bTypeService;

  @Autowired
  private BusinessEdgeTypeBusinessServiceIF         bEdgeTypeService;

  @Autowired
  private BusinessObjectBusinessServiceIF           bService;

  @Autowired
  private GeoObjectBusinessServiceIF                gService;

  @Autowired
  private GPRTransitionEventBusinessService         teService;

  @Autowired
  private UndirectedGraphTypeBusinessServiceIF      ugService;

  @Autowired
  private DirectedAcyclicGraphTypeBusinessServiceIF dagService;

  @Autowired
  private OrganizationBusinessServiceIF             orgService;

  @Autowired
  private ConceptClassBusinessServiceIF             cClassService;

  @Autowired
  private ConceptEdgeTypeBusinessServiceIF          cEdgeTypeService;

  @Autowired
  private ConceptObjectBusinessServiceIF            cObjectService;

  @Autowired
  private SourceAuthorityBusinessServiceIF          authorityService;

  @Autowired
  private DataSourceBusinessServiceIF               sourceService;

  @Override
  public void createExport(File zipfile, Set<BulkExportSection> sections)
  {
    try
    {
      File directory = Files.createTempDirectory("gpr-dump").toFile();

      try
      {
        export(sections, BulkExportSection.ORGANIZATIONS, this::exportOrganizations, directory);
        export(sections, BulkExportSection.DATA_SOURCES, this::exportDataSources, directory);
        export(sections, BulkExportSection.METADATA, this::exportMetadata, directory);
        export(sections, BulkExportSection.GEO_OBJECTS, this::exportGeoObjectData, directory);
        export(sections, BulkExportSection.HIERARCHIES, this::exportHierarchyData, directory);
        export(sections, BulkExportSection.DAGS, this::exportDagData, directory);
        export(sections, BulkExportSection.UNDIRECTED_GRAPHS, this::exportUndirectedGraphData, directory);
        export(sections, BulkExportSection.BUSINESS_OBJECTS, this::exportBusinessObjectData, directory);
        export(sections, BulkExportSection.BUSINESS_EDGES, this::exportBusinessEdgeData, directory);
        export(sections, BulkExportSection.EVENTS, this::exportHistoricalEventData, directory);
        export(sections, BulkExportSection.LIST_TYPES, this::exportListTypeData, directory);
        export(sections, BulkExportSection.USERS, this::exportUserData, directory);

        GeoRegistryUtil.zipDirectory(directory, zipfile);
      }
      finally
      {
        FileUtils.deleteDirectory(directory);
      }
    }
    catch (IOException e)
    {
      throw new ProgrammingErrorException(e);
    }

  }

  private interface ExportStep
  {
    void run(File directory) throws IOException;
  }

  private void export(Set<BulkExportSection> sections, BulkExportSection section, ExportStep step, File directory) throws IOException
  {
    if (sections.contains(section))
    {
      step.run(directory);
    }
  }

  private void exportOrganizations(File directory) throws IOException
  {
    File subdirectory = new File(directory, "organizations");
    subdirectory.mkdirs();

    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(subdirectory, "organizations.json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      gson.toJson(this.orgService.exportToJson(), writer);
    }
  }

  /**
   * Writes the source authorities and data sources. Geo objects and edges refer
   * to their data source by code, so these must be imported before them.
   */
  private void exportDataSources(File directory) throws IOException
  {
    File subdirectory = new File(directory, DATA_SOURCES_FOLDER);
    subdirectory.mkdirs();

    ObjectMapper mapper = dataSourceMapper();

    // Records are matched by code on import, so the oids of this server are
    // not exported
    List<SourceAuthorityDTO> authorities = this.authorityService.getAll().stream().map(authority -> {
      SourceAuthorityDTO dto = this.authorityService.toDTO(authority);
      dto.setOid(null);

      return dto;
    }).toList();

    List<DataSourceDTO> sources = this.sourceService.getAll().stream().map(source -> {
      DataSourceDTO dto = this.sourceService.toDTO(source);
      dto.setOid(null);

      return dto;
    }).toList();

    mapper.writerWithDefaultPrettyPrinter().writeValue(new File(subdirectory, AUTHORITIES_FILE), authorities);
    mapper.writerWithDefaultPrettyPrinter().writeValue(new File(subdirectory, DATA_SOURCES_FILE), sources);
  }

  /**
   * Mapper for the source authority and data source DTOs. LocalizedValue has an
   * isNull() method which Jackson would otherwise write as a "null" property it
   * can't read back, and null fields (the oid) are left out of the file.
   */
  public static ObjectMapper dataSourceMapper()
  {
    ObjectMapper mapper = new ObjectMapper();
    mapper.setSerializationInclusion(JsonInclude.Include.NON_NULL);
    mapper.configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false);
    mapper.addMixIn(LocalizedValue.class, LocalizedValueMixIn.class);

    return mapper;
  }

  @JsonIgnoreProperties({ "null" })
  private static abstract class LocalizedValueMixIn
  {
  }

  private void exportUserData(File directory) throws IOException
  {
    File subdirectory = new File(directory, "users");
    subdirectory.mkdirs();

    GeoprismUserQuery query = new GeoprismUserQuery(new QueryFactory());
    query.ORDER_BY_ASC(query.getUsername());

    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(subdirectory, "users.json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginArray();

      try (OIterator<? extends GeoprismUser> it = query.getIterator())
      {
        while (it.hasNext())
        {
          gson.toJson(UserInfo.toExportJSON(it.next()), writer);
        }
      }

      writer.endArray();
    }
  }

  private void exportListTypeData(File directory) throws IOException
  {
    File subdirectory = new File(directory, "list-type");
    subdirectory.mkdirs();

    ListTypeQuery query = new ListTypeQuery(new QueryFactory());

    try (OIterator<? extends ListType> it = query.getIterator())
    {
      List<? extends ListType> listTypes = it.getAll();

      for (ListType listType : listTypes)
      {
        try (JsonWriter writer = new JsonWriter(new FileWriter(new File(subdirectory, listType.getCode() + ".json"))))
        {
          Gson gson = new GsonBuilder().setPrettyPrinting().create();

          gson.toJson(listType.toJSON(false), writer);
        }
      }
    }
  }

  private void exportHistoricalEventData(File directory) throws IOException
  {
    File subdirectory = new File(directory, "events");
    subdirectory.mkdirs();

    exportTransitionEvents(subdirectory);
  }

  protected void exportTransitionEvents(File directory) throws IOException
  {
    Page<TransitionEvent> page = this.teService.getAll(1000, 1);

    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(directory, "transition-events.json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginArray();

      while (page.getResultSet().size() > 0)
      {
        List<TransitionEvent> results = page.getResultSet();

        for (TransitionEvent result : results)
        {
          JsonObject event = this.teService.toJSON(result, true);
          JsonArray transitions = event.get("transitions").getAsJsonArray();

          for (int i = 0; i < transitions.size(); i++)
          {
            JsonObject object = transitions.get(i).getAsJsonObject();
            object.remove(Transition.OID);
            object.addProperty("isNew", true);
          }

          gson.toJson(event, writer);
        }

        page = this.teService.getAll(page.getPageSize(), page.getPageNumber() + 1);
      }

      writer.endArray();
    }
  }

  protected void exportMetadata(File directory)
  {
    File subdir = new File(directory, "metadata");
    subdir.mkdirs();

    List<ServerOrganization> organizations = ServerOrganization.getOrganizations();

    XMLExporter exporter = new XMLExporter(organizations);
    exporter.build();
    exporter.write(new File(subdir, "metadata.xml"));

    // The terms of the concept classes are part of the metadata: classification
    // values on geo objects and business objects can only be imported once
    // their terms exist. They are written to their own folder because the
    // import reads every file in the metadata folder as XML.
    exportConceptData(directory);
  }

  protected void exportConceptData(File directory)
  {
    File objects = new File(directory, CONCEPT_OBJECTS_FOLDER);
    objects.mkdirs();

    File edges = new File(directory, CONCEPT_EDGES_FOLDER);
    edges.mkdirs();

    try
    {
      for (ConceptClass type : this.cClassService.getAll())
      {
        exportConceptObjectData(objects, type);
      }

      for (ConceptEdgeType type : this.cEdgeTypeService.getAll())
      {
        exportConceptEdgeData(edges, type);
      }
    }
    catch (IOException e)
    {
      throw new ProgrammingErrorException(e);
    }
  }

  protected void exportConceptObjectData(File directory, ConceptClass type) throws IOException
  {
    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(directory, type.getCode() + ".json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginArray();

      Long count = this.cObjectService.getCount(type);

      if (count == null)
      {
        count = 0L;
      }

      int pageSize = 1000;

      long skip = 0;

      while (skip < count)
      {
        for (ConceptObject result : this.cObjectService.getAll(type, skip, pageSize))
        {
          ObjectOverTimeDTO dto = this.cObjectService.toDTO(result);

          gson.toJson(JsonParser.parseString(ObjectOverTimeDTO.toJson(dto)), writer);
        }

        skip += pageSize;
      }

      writer.endArray();
    }
  }

  /**
   * Writes the edges of a concept edge type, i.e. the hierarchy of the terms.
   * The ends can be concepts of different concept classes, so the class of each
   * end is recorded per edge.
   */
  protected void exportConceptEdgeData(File directory, ConceptEdgeType type) throws IOException
  {
    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(directory, type.getCode() + ".json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginArray();

      MdEdge mdEdge = type.getMdEdge();
      Long count = new GraphQuery<Long>("SELECT COUNT(*) FROM " + mdEdge.getDbClassName()).getSingleResult();

      if (count == null)
      {
        count = 0L;
      }

      int pageSize = 1000;

      long skip = 0;

      while (skip < count)
      {
        StringBuilder statement = new StringBuilder();
        statement.append("SELECT uid AS uid, out.code AS sourceCode, out.@class AS sourceClass, in.code AS targetCode, in.@class AS targetClass, startDate AS startDate, endDate AS endDate");
        statement.append(" FROM " + mdEdge.getDbClassName());
        statement.append(" ORDER BY out.@rid, in.@rid");
        statement.append(" SKIP " + skip);
        statement.append(" LIMIT " + pageSize);

        GraphQuery<Map<String, Object>> query = new GraphQuery<Map<String, Object>>(statement.toString());

        for (Map<String, Object> result : query.getResults())
        {
          JsonObject object = new JsonObject();
          object.addProperty("uid", (String) result.get("uid"));
          object.addProperty("source", (String) result.get("sourceCode"));
          object.addProperty("sourceType", getConceptClassCode((String) result.get("sourceClass")));
          object.addProperty("target", (String) result.get("targetCode"));
          object.addProperty("targetType", getConceptClassCode((String) result.get("targetClass")));
          object.addProperty("startDate", GeoRegistryUtil.formatDate((Date) result.get("startDate"), false));
          object.addProperty("endDate", GeoRegistryUtil.formatDate((Date) result.get("endDate"), false));

          gson.toJson(object, writer);
        }

        skip += pageSize;
      }

      writer.endArray();
    }
  }

  private String getConceptClassCode(String dbClassName)
  {
    MdVertexDAOIF mdVertex = (MdVertexDAOIF) ObjectCache.getMdClassByTableName(dbClassName);

    return this.cClassService.getByMdVertex(mdVertex).getCode();
  }

  protected void exportGeoObjectData(File directory) throws IOException
  {
    File data = new File(directory, "geo-objects");
    data.mkdirs();

    List<ServerGeoObjectType> types = ServiceFactory.getMetadataCache().getAllGeoObjectTypes();

    for (ServerGeoObjectType type : types)
    {
      if (!type.getIsAbstract())
      {
        exportGeoObjectData(data, type);
      }
    }
  }

  protected void exportGeoObjectData(File directory, ServerGeoObjectType type) throws IOException
  {
    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(directory, type.getCode() + ".json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginArray();

      BasicVertexQuery query = new BasicVertexQuery(type, null);
      Long count = query.getCount();

      if (count == null)
      {
        count = 0L;
      }

      int pageSize = 1000;

      long skip = 0;

      while (skip < count)
      {
        query = new BasicVertexQuery(type, null);
        query.setLimit(pageSize);
        query.setSkip(skip);

        List<ServerGeoObjectIF> results = query.getResults();

        for (ServerGeoObjectIF result : results)
        {
          GeoObjectOverTime object = this.gService.toGeoObjectOverTime(result);

          gson.toJson(object.toJSON(), writer);
        }

        skip += pageSize;
      }

      writer.endArray();
    }
  }

  protected void exportHierarchyData(File directory) throws IOException
  {
    File data = new File(directory, "hierarchies");
    data.mkdirs();

    List<ServerHierarchyType> types = ServiceFactory.getMetadataCache().getAllHierarchyTypes();

    for (ServerHierarchyType type : types)
    {
      exportHierarchyData(data, type);
    }
  }

  protected void exportHierarchyData(File directory, ServerHierarchyType type) throws IOException
  {
    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(directory, type.getCode() + ".json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginArray();

      Long count = new GraphQuery<Long>("SELECT COUNT(*) FROM " + type.getMdEdgeDAO().getDBClassName()).getSingleResult();

      if (count == null)
      {
        count = 0L;
      }

      int pageSize = 1000;

      long skip = 0;

      while (skip < count)
      {
        StringBuilder statement = new StringBuilder();
        statement.append("SELECT uid AS uid, out.uid AS parentUid, out.@class AS parentClass, in.uid AS childUid, in.@class AS childClass, startDate AS startDate, endDate AS endDate, dataSource.code AS dataSourceCode");
        statement.append(" FROM " + type.getMdEdgeDAO().getDBClassName());
        statement.append(" ORDER BY out.@rid, in.@rid");
        statement.append(" SKIP " + skip);
        statement.append(" LIMIT " + pageSize);

        GraphQuery<Map<String, Object>> query = new GraphQuery<Map<String, Object>>(statement.toString());
        List<Map<String, Object>> results = query.getResults();

        for (Map<String, Object> result : results)
        {
          String uid = (String) result.get("uid");
          String parentUid = (String) result.get("parentUid");
          String parentClass = (String) result.get("parentClass");
          String childUid = (String) result.get("childUid");
          String childClass = (String) result.get("childClass");
          Date startDate = (Date) result.get("startDate");
          Date endDate = (Date) result.get("endDate");

          MdVertexDAOIF parentVertex = (MdVertexDAOIF) ObjectCache.getMdClassByTableName(parentClass);
          MdVertexDAOIF childVertex = (MdVertexDAOIF) ObjectCache.getMdClassByTableName(childClass);

          ServerGeoObjectType parentType = ServerGeoObjectType.get(parentVertex);
          ServerGeoObjectType childType = ServerGeoObjectType.get(childVertex);

          JsonObject object = new JsonObject();
          object.addProperty("uid", uid);
          object.addProperty("parentUid", parentUid);
          object.addProperty("parentType", parentType.getCode());
          object.addProperty("childUid", childUid);
          object.addProperty("childType", childType.getCode());
          object.addProperty("startDate", GeoRegistryUtil.formatDate(startDate, false));
          object.addProperty("endDate", GeoRegistryUtil.formatDate(endDate, false));

          addDataSource(object, result);

          gson.toJson(object, writer);
        }

        skip += pageSize;
      }

      writer.endArray();
    }
  }

  private void addDataSource(JsonObject object, Map<String, Object> result)
  {
    Object dataSourceCode = result.get("dataSourceCode");

    if (dataSourceCode != null)
    {
      object.addProperty("dataSource", dataSourceCode.toString());
    }
  }

  protected void exportDagData(File directory) throws IOException
  {
    File data = new File(directory, "dags");
    data.mkdirs();

    List<DirectedAcyclicGraphType> types = this.dagService.getAll();

    for (DirectedAcyclicGraphType type : types)
    {
      exportGraphEdges(data, type.getCode(), DirectedAcyclicGraphType.CLASS, type.getMdEdge());
    }
  }

  protected void exportUndirectedGraphData(File directory) throws IOException
  {
    File data = new File(directory, "undirected-graphs");
    data.mkdirs();

    List<UndirectedGraphType> types = this.ugService.getAll();

    for (UndirectedGraphType type : types)
    {
      exportGraphEdges(data, type.getCode(), UndirectedGraphType.CLASS, type.getMdEdge());
    }
  }

  protected void exportGraphEdges(File directory, String code, String graphTypeClass, MdEdge mdEdge) throws IOException
  {
    Set<String> keys = new TreeSet<String>();

    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(directory, code + ".json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginObject();
      writer.name("graphTypes");

      writer.beginArray();

      writer.beginObject();
      writer.name("graphTypeClass");
      writer.value(graphTypeClass);
      writer.name("code");
      writer.value(code);

      writer.name("edges");
      writer.beginArray();

      Long count = new GraphQuery<Long>("SELECT COUNT(*) FROM " + mdEdge.getDbClassName()).getSingleResult();

      if (count == null)
      {
        count = 0L;
      }

      int pageSize = 1000;

      long skip = 0;

      while (skip < count)
      {
        StringBuilder statement = new StringBuilder();
        statement.append("SELECT out.code AS sourceCode, out.@class AS sourceClass, in.code AS targetCode, in.@class AS targetClass, startDate AS startDate, endDate AS endDate, dataSource.code AS dataSourceCode");
        statement.append(" FROM " + mdEdge.getDbClassName());
        statement.append(" ORDER BY out.@rid, in.@rid");
        statement.append(" SKIP " + skip);
        statement.append(" LIMIT " + pageSize);

        GraphQuery<Map<String, Object>> query = new GraphQuery<Map<String, Object>>(statement.toString());
        List<Map<String, Object>> results = query.getResults();

        for (Map<String, Object> result : results)
        {
          String sourceCode = (String) result.get("sourceCode");
          String sourceClass = (String) result.get("sourceClass");
          String targetCode = (String) result.get("targetCode");
          String targetClass = (String) result.get("targetClass");
          Date startDate = (Date) result.get("startDate");
          Date endDate = (Date) result.get("endDate");

          MdVertexDAOIF sourceVertex = (MdVertexDAOIF) ObjectCache.getMdClassByTableName(sourceClass);
          MdVertexDAOIF targetVertex = (MdVertexDAOIF) ObjectCache.getMdClassByTableName(targetClass);

          ServerGeoObjectType sourceType = ServerGeoObjectType.get(sourceVertex);
          ServerGeoObjectType targetType = ServerGeoObjectType.get(targetVertex);

          // Codes are only unique within a type, so the key includes the types.
          // An undirected edge can be stored in either direction, so only for
          // undirected graphs are A-B and B-A the same edge.
          String sourceKey = sourceType.getCode() + ":" + sourceCode;
          String targetKey = targetType.getCode() + ":" + targetCode;
          boolean undirected = UndirectedGraphType.CLASS.equals(graphTypeClass);

          String key = ( undirected && sourceKey.compareTo(targetKey) < 0 ) ? targetKey + "|" + sourceKey : sourceKey + "|" + targetKey;

          if (!keys.contains(key))
          {
            JsonObject object = new JsonObject();
            object.addProperty("source", sourceCode);
            object.addProperty("sourceType", sourceType.getCode());
            object.addProperty("target", targetCode);
            object.addProperty("targetType", targetType.getCode());
            object.addProperty("startDate", GeoRegistryUtil.formatDate(startDate, false));
            object.addProperty("endDate", GeoRegistryUtil.formatDate(endDate, false));

            addDataSource(object, result);

            gson.toJson(object, writer);

            keys.add(key);
          }
        }

        skip += pageSize;
      }

      // End edges array
      writer.endArray();

      // End Graph Type Object
      writer.endObject();

      // End Graph Type array
      writer.endArray();

      // End Main object
      writer.endObject();
    }
  }

  protected void exportBusinessObjectData(File directory) throws IOException
  {
    File data = new File(directory, "business-objects");
    data.mkdirs();

    List<BusinessType> types = this.bTypeService.getAll();

    for (BusinessType type : types)
    {
      exportBusinessObjectData(data, type);
    }
  }

  protected void exportBusinessObjectData(File directory, BusinessType type) throws IOException
  {
    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(directory, type.getCode() + ".json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginArray();

      Long count = this.bService.getCount(type);

      if (count == null)
      {
        count = 0L;
      }

      int pageSize = 1000;

      long skip = 0;

      while (skip < count)
      {
        List<BusinessObject> results = this.bService.getAll(type, skip, pageSize);

        for (BusinessObject result : results)
        {
          ObjectOverTimeDTO dto = this.bService.toDTO(result);

          gson.toJson(JsonParser.parseString(ObjectOverTimeDTO.toJson(dto)), writer);
        }

        skip += pageSize;
      }

      writer.endArray();
    }
  }

  protected void exportBusinessEdgeData(File directory) throws IOException
  {
    File data = new File(directory, "business-edges");
    data.mkdirs();

    List<BusinessEdgeType> types = this.bEdgeTypeService.getAll();

    for (BusinessEdgeType type : types)
    {
      exportBusinessEdgeData(data, type);
    }
  }

  private String getGeoObjectTypeCode(String dbClassName)
  {
    MdVertexDAOIF mdVertex = (MdVertexDAOIF) ObjectCache.getMdClassByTableName(dbClassName);

    return ServerGeoObjectType.get(mdVertex).getCode();
  }

  protected void exportBusinessEdgeData(File directory, BusinessEdgeType type) throws IOException
  {
    try (JsonWriter writer = new JsonWriter(new FileWriter(new File(directory, type.getCode() + ".json"))))
    {
      Gson gson = new GsonBuilder().setPrettyPrinting().create();

      writer.beginObject();
      writer.name("edgeTypes");

      writer.beginArray();

      writer.beginObject();
      writer.name("code");
      writer.value(type.getCode());

      writer.name("edges");
      writer.beginArray();

      MdEdge mdEdge = type.getMdEdge();
      Long count = new GraphQuery<Long>("SELECT COUNT(*) FROM " + mdEdge.getDbClassName()).getSingleResult();

      if (count == null)
      {
        count = 0L;
      }

      int pageSize = 1000;

      long skip = 0;

      while (skip < count)
      {
        StringBuilder statement = new StringBuilder();
        statement.append("SELECT uid AS uid, out.code AS sourceCode, out.@class AS sourceClass, in.code AS targetCode, in.@class AS targetClass, startDate AS startDate, endDate AS endDate");
        statement.append(" FROM " + mdEdge.getDbClassName());
        statement.append(" ORDER BY out.@rid, in.@rid");
        statement.append(" SKIP " + skip);
        statement.append(" LIMIT " + pageSize);

        GraphQuery<Map<String, Object>> query = new GraphQuery<Map<String, Object>>(statement.toString());
        List<Map<String, Object>> results = query.getResults();

        for (Map<String, Object> result : results)
        {
          String sourceCode = (String) result.get("sourceCode");
          String targetCode = (String) result.get("targetCode");
          Date startDate = (Date) result.get("startDate");
          Date endDate = (Date) result.get("endDate");

          JsonObject object = new JsonObject();
          object.addProperty("uid", (String) result.get("uid"));
          object.addProperty("source", sourceCode);
          object.addProperty("target", targetCode);
          object.addProperty("startDate", GeoRegistryUtil.formatDate(startDate, false));
          object.addProperty("endDate", GeoRegistryUtil.formatDate(endDate, false));

          // The edge type doesn't define which geo object type a geo object
          // end belongs to, so it is recorded per edge
          if (type.getIsParentGeoObject())
          {
            object.addProperty("sourceType", getGeoObjectTypeCode((String) result.get("sourceClass")));
          }

          if (type.getIsChildGeoObject())
          {
            object.addProperty("targetType", getGeoObjectTypeCode((String) result.get("targetClass")));
          }

          gson.toJson(object, writer);
        }

        skip += pageSize;
      }

      // End edges array
      writer.endArray();

      // End Edge Type Object
      writer.endObject();

      // End Edge Type array
      writer.endArray();

      // End Main object
      writer.endObject();
    }
  }

}
