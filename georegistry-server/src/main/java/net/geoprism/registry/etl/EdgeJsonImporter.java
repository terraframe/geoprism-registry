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
package net.geoprism.registry.etl;

import java.io.IOException;
import java.io.InputStream;
import java.util.Date;
import java.util.Optional;

import org.apache.commons.io.IOUtils;
import org.axonframework.eventhandling.GenericEventMessage;
import org.axonframework.eventhandling.gateway.EventGateway;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonSyntaxException;
import com.runwaysdk.business.graph.GraphQuery;
import com.runwaysdk.resource.ApplicationResource;

import net.geoprism.registry.DataNotFoundException;
import net.geoprism.registry.GeoRegistryUtil;
import net.geoprism.registry.axon.event.repository.GeoObjectApplyEdgeEvent;
import net.geoprism.registry.axon.projection.RepositoryProjection;
import net.geoprism.registry.cache.Cache;
import net.geoprism.registry.etl.upload.ImportConfiguration.ImportStrategy;
import net.geoprism.registry.graph.DataSource;
import net.geoprism.registry.model.EdgeType;
import net.geoprism.registry.model.GraphType;
import net.geoprism.registry.model.ServerGeoObjectType;
import net.geoprism.registry.service.business.EdgeTypeBusinessServiceIF;
import net.geoprism.registry.service.business.ServiceFactory;
import net.geoprism.registry.view.TypeClass;
import net.geoprism.registry.view.TypeInfo;

public class EdgeJsonImporter
{
  private static final Logger       logger = LoggerFactory.getLogger(EdgeJsonImporter.class);

  private ApplicationResource       resource;

  private Date                      startDate;

  private Date                      endDate;

  private DataSource                source;

  private boolean                   validate;

  private EventGateway              gateway;

  private RepositoryProjection      projection;

  private EdgeTypeBusinessServiceIF service;

  public EdgeJsonImporter(ApplicationResource resource, Date startDate, Date endDate, DataSource source, boolean validate)
  {
    this.resource = resource;
    this.startDate = startDate;
    this.endDate = endDate;
    this.source = source;
    this.validate = validate;

    this.gateway = ServiceFactory.getBean(EventGateway.class);
    this.projection = ServiceFactory.getBean(RepositoryProjection.class);
    this.service = ServiceFactory.getBean(EdgeTypeBusinessServiceIF.class);
  }

  private long count = 0;

  /**
   * @return the number of edges imported by {@link #importData()}
   */
  public long getCount()
  {
    return this.count;
  }

  public void importData() throws JsonSyntaxException, IOException
  {
    try (InputStream stream = resource.openNewStream())
    {
      JsonObject data = JsonParser.parseString(IOUtils.toString(stream, "UTF-8")).getAsJsonObject();

      JsonArray graphTypes = data.get("graphTypes").getAsJsonArray();

      for (int i = 0; i < graphTypes.size(); ++i)
      {
        JsonObject joGraphType = graphTypes.get(i).getAsJsonObject();

        final String graphTypeClass = joGraphType.get("graphTypeClass").getAsString();
        final String code = joGraphType.get("code").getAsString();

        final GraphType graphType = this.service.getByCode(graphTypeClass, code);
        String edgeType = EdgeType.getTypeCode(graphType);

        JsonArray edges = joGraphType.get("edges").getAsJsonArray();

        logger.info("About to import [" + edges.size() + "] edges as MdEdge [" + graphType.getCode() + "].");

        for (int j = 0; j < edges.size(); ++j)
        {
          JsonObject joEdge = edges.get(j).getAsJsonObject();

          String sourceCode = joEdge.get("source").getAsString();
          TypeInfo sourceType = new TypeInfo(TypeClass.GEO_OBJECT_TYPE, joEdge.get("sourceType").getAsString());
          String targetCode = joEdge.get("target").getAsString();
          TypeInfo targetType = new TypeInfo(TypeClass.GEO_OBJECT_TYPE, joEdge.get("targetType").getAsString());
          Date startDate = joEdge.has("startDate") ? GeoRegistryUtil.parseDate(joEdge.get("startDate").getAsString()) : this.startDate;
          Date endDate = GeoRegistryUtil.clampEndDate(joEdge.has("endDate") ? GeoRegistryUtil.parseDate(joEdge.get("endDate").getAsString()) : this.endDate);

          // UID

          // An edge's own data source (bulk export) takes precedence over the
          // data source given for the whole file
          String dataSource = joEdge.has("dataSource") ? joEdge.get("dataSource").getAsString() : ( source != null ? source.getCode() : null );

          GeoObjectApplyEdgeEvent event = new GeoObjectApplyEdgeEvent(sourceCode, sourceType, graphType.getTypeInfo(), targetCode, targetType, startDate, endDate, dataSource, ImportStrategy.NEW_ONLY, validate);

          this.gateway.publish(GenericEventMessage.asEventMessage(event));

          this.count++;

          if (j % 500 == 0)
          {
            logger.info("Imported record " + j + ".");
          }
        }
      }
    }
    finally
    {
    }

  }

  public static Object getOrFetchRid(Cache<String, Object> ridCache, String code, String typeCode)
  {
    String typeDbClassName = ServerGeoObjectType.get(typeCode).getDBClassName();

    Optional<Object> optional = ridCache.get(typeCode + "$#!" + code);

    return optional.orElseGet(() -> {
      GraphQuery<Object> query = new GraphQuery<Object>("select @rid from " + typeDbClassName + " where code=:code;");
      query.setParameter("code", code);

      Object rid = query.getSingleResult();

      if (rid == null)
      {
        throw new DataNotFoundException("Could not find Geo-Object with code " + code + " on table " + typeDbClassName);
      }

      ridCache.put(typeCode + "$#!" + code, rid);

      return rid;
    });
  }

}
