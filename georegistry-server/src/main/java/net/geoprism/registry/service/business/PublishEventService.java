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

import java.util.Arrays;
import java.util.Date;
import java.util.HashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.Future;

import org.apache.commons.lang3.StringUtils;
import org.axonframework.eventhandling.DomainEventMessage;
import org.axonframework.eventhandling.GapAwareTrackingToken;
import org.axonframework.eventhandling.GenericEventMessage;
import org.axonframework.eventhandling.gateway.EventGateway;
import org.axonframework.eventsourcing.eventstore.DomainEventStream;
import org.commongeoregistry.adapter.constants.DefaultAttribute;
import org.commongeoregistry.adapter.dataaccess.GeoObject;
import org.commongeoregistry.adapter.dataaccess.GeoObjectOverTime;
import org.commongeoregistry.adapter.metadata.AttributeClassificationType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.concurrent.ConcurrentTaskExecutor;
import org.springframework.stereotype.Service;

import com.runwaysdk.Pair;
import com.runwaysdk.dataaccess.transaction.Transaction;
import com.runwaysdk.session.Request;

import net.geoprism.registry.Commit;
import net.geoprism.registry.Publish;
import net.geoprism.registry.axon.config.RegistryEventStore;
import net.geoprism.registry.axon.event.remote.RemoteEvent;
import net.geoprism.registry.axon.event.remote.RemoteGeoObjectApplyExternalIdEvent;
import net.geoprism.registry.axon.event.remote.RemoteGeoObjectCreateEdgeEvent;
import net.geoprism.registry.axon.event.remote.RemoteGeoObjectEvent;
import net.geoprism.registry.axon.event.remote.RemoteGeoObjectRemoveExternalIdEvent;
import net.geoprism.registry.axon.event.remote.RemoteGeoObjectSetParentEvent;
import net.geoprism.registry.axon.event.remote.RemoteObjectApplyEdgeEvent;
import net.geoprism.registry.axon.event.remote.RemoteObjectApplyEvent;
import net.geoprism.registry.axon.event.remote.RemoteObjectRemoveEdgeEvent;
import net.geoprism.registry.axon.event.repository.BusinessObjectApplyEvent;
import net.geoprism.registry.axon.event.repository.ConceptObjectApplyEvent;
import net.geoprism.registry.axon.event.repository.EventPhase;
import net.geoprism.registry.axon.event.repository.GeoObjectApplyEdgeEvent;
import net.geoprism.registry.axon.event.repository.GeoObjectApplyEvent;
import net.geoprism.registry.axon.event.repository.GeoObjectApplyExternalIdEvent;
import net.geoprism.registry.axon.event.repository.GeoObjectCreateParentEvent;
import net.geoprism.registry.axon.event.repository.GeoObjectRemoveExternalIdEvent;
import net.geoprism.registry.axon.event.repository.GeoObjectRemoveParentEvent;
import net.geoprism.registry.axon.event.repository.GeoObjectUpdateParentEvent;
import net.geoprism.registry.axon.event.repository.InMemoryEventMerger;
import net.geoprism.registry.axon.event.repository.ObjectApplyEdgeEvent;
import net.geoprism.registry.axon.event.repository.ObjectRemoveEdgeEvent;
import net.geoprism.registry.axon.event.repository.RepositoryEvent;
import net.geoprism.registry.etl.upload.ImportConfiguration.ImportStrategy;
import net.geoprism.registry.event.EmptyPublishException;
import net.geoprism.registry.graph.ConceptSet;
import net.geoprism.registry.model.ServerGeoObjectIF;
import net.geoprism.registry.model.ServerGeoObjectType;
import net.geoprism.registry.progress.Progress;
import net.geoprism.registry.progress.ProgressService;
import net.geoprism.registry.view.ObjectOverTimeDTO;
import net.geoprism.registry.view.PublishDTO;
import net.geoprism.registry.view.TypeInfo;

@Service
public class PublishEventService
{
  private static final String            PROGRESS_KEY = "publish";

  private static final Logger            logger       = LoggerFactory.getLogger(PublishEventService.class);

  @Autowired
  private RegistryEventStore             store;

  @Autowired
  private EventGateway                   gateway;

  @Autowired
  private PublishBusinessServiceIF       publishService;

  @Autowired
  private DataSourceBusinessServiceIF    sourceService;

  @Autowired
  private GeoObjectBusinessServiceIF     service;

  @Autowired
  private ConceptSetBusinessServiceIF    cSetService;

  @Autowired
  private CommitBusinessServiceIF        commitService;

  @Autowired
  private HierarchyTypeBusinessServiceIF hiearchyService;

  @Autowired
  public ConcurrentTaskExecutor          executor;

  @Transaction
  public Pair<Publish, Future<?>> publish(PublishDTO configuration) throws InterruptedException
  {
    // Add all types in a hierarchy to the exported geo object types
    List<String> codes = configuration.getHierarchyTypes() //
        .map(code -> this.hiearchyService.getOrThrow(code)) //
        .map(hierarchy -> this.hiearchyService.getAllTypes(hierarchy)) //
        .flatMap(List::stream) //
        .map(type -> type.getCode()) //
        .toList();

    codes.stream().forEach(configuration::addGeoObjectType);

    Publish publish = this.publishService.create(configuration);

    logger.info("Publishing root SKG - " + publish.getOid());

    Future<?> f = this.executor.submit(() -> {
      this.execute(publish);
    });

    return new Pair<>(publish, f);
  }

  @Request
  public void execute(Publish publish)
  {
    this.createNewCommit(publish);
  }

  @Transaction
  public Commit createNewCommit(Publish publish)
  {
    try
    {
      logger.info("Adding new commit - " + publish.getOid());

      ProgressService.put(PROGRESS_KEY, new Progress(0L, 100L, ""));

      PublishDTO dto = publish.toDTO();

      // First ensure all classifications are published
      List<Publish> dependencies = new LinkedList<>();
      dependencies.addAll(this.createClassificationDependencies(dto));

      Optional<Commit> previous = this.commitService.getLatest(publish);

      Long lastGlobalIndex = previous.map(p -> p.getLastOriginGlobalIndex()).orElse(Long.valueOf(0));
      Integer versionNumber = previous.map(p -> p.getVersionNumber() + 1).orElse(Integer.valueOf(1));

      GapAwareTrackingToken start = new GapAwareTrackingToken(lastGlobalIndex, new LinkedList<>());

      Commit commit = publish(publish, start, versionNumber);

      // Determine all of the dependent commits
      previous.ifPresent(p -> commit.addDependency(p).apply());

      dependencies.addAll(this.publishService.getRemoteFor(dto));

      for (Publish dependency : dependencies)
      {
        // We only need to add the latest commit as a dependency because the
        // latest commit will have a dependency on its previous version if one
        // exists
        this.commitService.getLatest(dependency).ifPresent(latest -> commit.addDependency(latest).apply());
      }

      return commit;
    }
    finally
    {

      try
      {
        ProgressService.put(PROGRESS_KEY, new Progress(100L, 100L, ""));
      }
      finally
      {
        ProgressService.remove(PROGRESS_KEY);
      }
    }
  }

  private List<Publish> createClassificationDependencies(PublishDTO dto)
  {
    // Multiple classification attributes may reference the same concept set
    // over the same date range. Only process each unique combination once.
    Set<List<Object>> seen = new HashSet<>();

    return dto.getGeoObjectTypes().map(code -> ServerGeoObjectType.get(code)) //
        .flatMap(t -> t.getAttributes().stream()) //
        .filter(a -> a instanceof net.geoprism.registry.graph.AttributeClassificationType) //
        .map(a -> (AttributeClassificationType) a.toDTO()) //
        .filter(c -> seen.add(Arrays.asList(c.getConceptSet(), c.getStartDate(), c.getEndDate()))) //
        .map(classification -> {
          ConceptSet set = this.cSetService.getByCodeOrThrow(classification.getConceptSet());

          logger.info("Found concept set dependency - " + set.getOid());

          Publish publish = this.publishService.getFor(set, classification.getStartDate(), classification.getEndDate());

          if (publish == null)
          {
            PublishDTO configuration = new PublishDTO(set.getLabel().getValue(), classification.getStartDate(), classification.getStartDate(), classification.getEndDate());
            configuration.setConceptSet(classification.getConceptSet());

            this.cSetService.getConceptClasses(set).forEach(cClass -> {
              configuration.addConceptClass(cClass.getCode());
            });

            this.cSetService.getConceptEdgeTypes(set).forEach(cType -> {
              configuration.addConceptEdgeType(cType.getCode());
            });

            publish = this.publishService.create(configuration);

            logger.info("Creating dependency concept set SKG - " + publish.getOid());
          }
          else
          {
            logger.info("Found existing concept set SKG - " + publish.getOid());
          }

          // Remember the latest commit before attempting a new one. An empty
          // publish can fail either after creating a commit (no relevant events
          // in range) or before creating one (no events at all), so on failure
          // only a commit created by this attempt may be removed. Deleting the
          // previous commit would orphan every SKG commit that depends on it.
          final Optional<String> previousOid = this.commitService.getLatest(publish).map(Commit::getOid);

          try
          {
            createNewCommit(publish);
          }
          catch (EmptyPublishException e)
          {
            this.commitService.getLatest(publish) //
                .filter(latest -> !previousOid.equals(Optional.of(latest.getOid()))) //
                .ifPresent(latest -> {
                  logger.info("Removing empty concept set commit - " + latest.getOid());

                  this.commitService.delete(latest);
                });
          }

          return publish;
        }).toList();
  }

  protected Commit publish(Publish publish, GapAwareTrackingToken start, Integer versionNumber)
  {
    long total = 0;
    PublishDTO dto = publish.toDTO();

    GapAwareTrackingToken end = (GapAwareTrackingToken) this.store.createHeadToken();

    if (end != null && start.getIndex() < end.getIndex())
    {
      Commit commit = this.commitService.create(publish, versionNumber, end.getIndex());

      logger.info("Publishing commit - " + commit.getOid());

      Progress progress = new Progress(0L, ( end.getIndex() - start.getIndex() ), commit.getOid());

      ProgressService.put(PROGRESS_KEY, progress);

      Set<String> sources = new TreeSet<String>();

      total += processEventType(start, end, EventPhase.OBJECT, publish, commit, dto, sources, progress);

      total += processEventType(start, end, EventPhase.EDGE, publish, commit, dto, sources, progress);

      if (total == 0)
      {
        throw new EmptyPublishException();
      }

      // Add the sources as a dependency to the commit
      sources.stream() //
          .map(code -> this.sourceService.getByCode(code)) //
          .filter(Optional::isPresent) //
          .map(Optional::get) //
          .forEach(source -> {
            this.commitService.addSource(commit, source);
          });

      logger.info("Finished publishing commit - " + commit.getOid() + " - " + total + " events");

      return commit;
    }

    throw new EmptyPublishException();
  }

  private RemoteEvent build(Publish publish, Commit commit, RepositoryEvent event, Set<String> sources)
  {
    if (event instanceof GeoObjectApplyEvent)
    {
      String oJson = ( (GeoObjectApplyEvent) event ).getObject();
      TypeInfo type = ( (GeoObjectApplyEvent) event ).getType();
      Boolean isNew = ( (GeoObjectApplyEvent) event ).getIsNew();
      String code = ( (GeoObjectApplyEvent) event ).getCode();

      // Possible optimization - Directly convert from GeoObjectOverTime to
      // GeoObject for a given time without using a ServerGeoObject

      ServerGeoObjectIF object = this.service.getGeoObjectByCode(code, type.getTypeCode());

      this.service.populate(object, GeoObjectOverTime.fromJSON(ServiceFactory.getAdapter(), oJson));

      GeoObject dto = this.service.toGeoObject(object, publish.getForDate(), false);

      String dataSource = (String) dto.getValue(DefaultAttribute.DATA_SOURCE.getName());

      if (!StringUtils.isBlank(dataSource))
      {
        sources.add(dataSource);
      }

      return new RemoteGeoObjectEvent(commit.getUid(), code, isNew, dto.toJSON().toString(), type, publish.getStartDate(), publish.getEndDate());
    }
    else if (event instanceof GeoObjectApplyExternalIdEvent)
    {
      String code = ( (GeoObjectApplyExternalIdEvent) event ).getCode();
      TypeInfo type = ( (GeoObjectApplyExternalIdEvent) event ).getType();
      String authority = ( (GeoObjectApplyExternalIdEvent) event ).getAuthority();
      String externalId = ( (GeoObjectApplyExternalIdEvent) event ).getExternalId();
      ImportStrategy strategy = ( (GeoObjectApplyExternalIdEvent) event ).getStrategy();

      return new RemoteGeoObjectApplyExternalIdEvent(commit.getUid(), code, type, authority, externalId, strategy);
    }
    else if (event instanceof GeoObjectRemoveExternalIdEvent)
    {
      String code = ( (GeoObjectRemoveExternalIdEvent) event ).getCode();
      TypeInfo type = ( (GeoObjectRemoveExternalIdEvent) event ).getType();
      String authority = ( (GeoObjectRemoveExternalIdEvent) event ).getAuthority();

      return new RemoteGeoObjectRemoveExternalIdEvent(commit.getUid(), code, type, authority);
    }

    else if (event instanceof GeoObjectCreateParentEvent)
    {
      String code = ( (GeoObjectCreateParentEvent) event ).getCode();
      TypeInfo type = ( (GeoObjectCreateParentEvent) event ).getType();
      String edgeUid = ( (GeoObjectCreateParentEvent) event ).getEdgeUid();
      TypeInfo edgeType = ( (GeoObjectCreateParentEvent) event ).getEdgeType();
      TypeInfo parentType = ( (GeoObjectCreateParentEvent) event ).getParentType();
      String parentCode = ( (GeoObjectCreateParentEvent) event ).getParentCode();
      String dataSource = ( (GeoObjectCreateParentEvent) event ).getDataSource();

      if (!StringUtils.isBlank(dataSource))
      {
        sources.add(dataSource);
      }

      return new RemoteGeoObjectSetParentEvent(commit.getUid(), code, type, edgeUid, edgeType, publish.getStartDate(), publish.getEndDate(), parentCode, parentType, dataSource);
    }
    else if (event instanceof GeoObjectUpdateParentEvent)
    {
      String code = ( (GeoObjectUpdateParentEvent) event ).getCode();
      TypeInfo type = ( (GeoObjectUpdateParentEvent) event ).getType();
      String edgeUid = ( (GeoObjectUpdateParentEvent) event ).getEdgeUid();
      TypeInfo edgeType = ( (GeoObjectUpdateParentEvent) event ).getEdgeType();
      TypeInfo parentType = ( (GeoObjectUpdateParentEvent) event ).getParentType();
      String parentCode = ( (GeoObjectUpdateParentEvent) event ).getParentCode();
      String dataSource = ( (GeoObjectUpdateParentEvent) event ).getDataSource();

      if (!StringUtils.isBlank(dataSource))
      {
        sources.add(dataSource);
      }

      return new RemoteGeoObjectSetParentEvent(commit.getUid(), code, type, edgeUid, edgeType, publish.getStartDate(), publish.getEndDate(), parentCode, parentType, dataSource);
    }
    else if (event instanceof GeoObjectRemoveParentEvent)
    {
      String code = ( (GeoObjectRemoveParentEvent) event ).getCode();
      TypeInfo type = ( (GeoObjectRemoveParentEvent) event ).getType();
      String edgeUid = ( (GeoObjectRemoveParentEvent) event ).getEdgeUid();
      TypeInfo edgeType = ( (GeoObjectRemoveParentEvent) event ).getEdgeType();

      return new RemoteGeoObjectSetParentEvent(commit.getUid(), code, type, edgeUid, edgeType, publish.getStartDate(), publish.getEndDate(), null, null, null);
    }
    else if (event instanceof GeoObjectApplyEdgeEvent)
    {
      String sourceCode = ( (GeoObjectApplyEdgeEvent) event ).getSourceCode();
      TypeInfo sourceType = ( (GeoObjectApplyEdgeEvent) event ).getSourceType();
      String edgeUid = ( (GeoObjectApplyEdgeEvent) event ).getEdgeUid();
      TypeInfo edgeType = ( (GeoObjectApplyEdgeEvent) event ).getEdgeType();
      String targetCode = ( (GeoObjectApplyEdgeEvent) event ).getTargetCode();
      TypeInfo targetType = ( (GeoObjectApplyEdgeEvent) event ).getTargetType();
      Date startDate = ( (GeoObjectApplyEdgeEvent) event ).getStartDate();
      Date endDate = ( (GeoObjectApplyEdgeEvent) event ).getEndDate();
      String dataSource = ( (GeoObjectApplyEdgeEvent) event ).getDataSource();

      if (!StringUtils.isBlank(dataSource))
      {
        sources.add(dataSource);
      }

      return new RemoteGeoObjectCreateEdgeEvent(commit.getUid(), sourceCode, sourceType, edgeUid, edgeType, startDate, endDate, targetCode, targetType, dataSource);
    }
    else if (event instanceof BusinessObjectApplyEvent)
    {
      ObjectOverTimeDTO dto = ( (BusinessObjectApplyEvent) event ).getObject();
      String code = ( (BusinessObjectApplyEvent) event ).getCode();
      TypeInfo type = ( (BusinessObjectApplyEvent) event ).getType();

      // TODO: Use business object service to get the data source??
      String dataSource = dto.has(DefaultAttribute.DATA_SOURCE.getName()) ? dto.getValue(DefaultAttribute.DATA_SOURCE.getName()) : null;

      if (!StringUtils.isBlank(dataSource))
      {
        sources.add(dataSource);
      }

      return new RemoteObjectApplyEvent(commit.getUid(), code, type, dto.toDate(publish.getForDate()), publish.getStartDate(), publish.getEndDate());
    }
    else if (event instanceof ConceptObjectApplyEvent)
    {
      ObjectOverTimeDTO dto = ( (ConceptObjectApplyEvent) event ).getObject();
      String code = ( (ConceptObjectApplyEvent) event ).getCode();
      TypeInfo type = ( (ConceptObjectApplyEvent) event ).getType();

      String dataSource = dto.has(DefaultAttribute.DATA_SOURCE.getName()) ? dto.getValue(DefaultAttribute.DATA_SOURCE.getName()) : null;

      if (!StringUtils.isBlank(dataSource))
      {
        sources.add(dataSource);
      }

      return new RemoteObjectApplyEvent(commit.getUid(), code, type, dto.toDate(publish.getForDate()), publish.getStartDate(), publish.getEndDate());
    }
    else if (event instanceof ObjectApplyEdgeEvent)
    {
      String sourceCode = ( (ObjectApplyEdgeEvent) event ).getSourceCode();
      TypeInfo sourceType = ( (ObjectApplyEdgeEvent) event ).getSourceType();
      String edgeUid = ( (ObjectApplyEdgeEvent) event ).getEdgeUid();
      TypeInfo edgeType = ( (ObjectApplyEdgeEvent) event ).getEdgeType();
      String targetCode = ( (ObjectApplyEdgeEvent) event ).getTargetCode();
      TypeInfo targetType = ( (ObjectApplyEdgeEvent) event ).getTargetType();
      Date startDate = ( (ObjectApplyEdgeEvent) event ).getStartDate();
      Date endDate = ( (ObjectApplyEdgeEvent) event ).getEndDate();
      String dataSource = ( (ObjectApplyEdgeEvent) event ).getDataSource();

      if (!StringUtils.isBlank(dataSource))
      {
        sources.add(dataSource);
      }

      return new RemoteObjectApplyEdgeEvent(commit.getUid(), sourceCode, sourceType, edgeUid, edgeType, targetCode, targetType, startDate, endDate, dataSource);
    }
    else if (event instanceof ObjectRemoveEdgeEvent)
    {
      String sourceCode = ( (ObjectRemoveEdgeEvent) event ).getSourceCode();
      TypeInfo sourceType = ( (ObjectRemoveEdgeEvent) event ).getSourceType();
      String edgeUid = ( (ObjectRemoveEdgeEvent) event ).getEdgeUid();
      TypeInfo edgeType = ( (ObjectRemoveEdgeEvent) event ).getEdgeType();
      String targetCode = ( (ObjectRemoveEdgeEvent) event ).getTargetCode();
      TypeInfo targetType = ( (ObjectRemoveEdgeEvent) event ).getTargetType();
      Date startDate = ( (ObjectRemoveEdgeEvent) event ).getStartDate();
      Date endDate = ( (ObjectRemoveEdgeEvent) event ).getEndDate();
      String dataSource = ( (ObjectRemoveEdgeEvent) event ).getDataSource();

      if (!StringUtils.isBlank(dataSource))
      {
        sources.add(dataSource);
      }

      return new RemoteObjectRemoveEdgeEvent(commit.getUid(), sourceCode, sourceType, edgeUid, edgeType, targetCode, targetType, startDate, endDate, dataSource);
    }

    throw new UnsupportedOperationException("Events of type [" + event.getClass().getName() + "] do not support being published");
  }

  protected long processEventType(GapAwareTrackingToken start, GapAwareTrackingToken end, EventPhase phase, Publish publish, Commit commit, PublishDTO dto, Set<String> source, Progress progress)
  {
    long limit = 1000;
    long offset = 0;

    long total = 0;

    List<String> baseObjectIds = null;

    while ( ( baseObjectIds = this.store.getBaseObjectIds(start, end, phase, limit, offset) ).size() > 0)
    {
      for (String baseObjectId : baseObjectIds)
      {
        InMemoryEventMerger merger = new InMemoryEventMerger();
        DomainEventStream stream = this.store.readEvents(baseObjectId, start, end);

        while (stream.hasNext())
        {
          DomainEventMessage<?> message = stream.next();

          Object payload = message.getPayload();

          if (payload instanceof RepositoryEvent)
          {
            RepositoryEvent event = (RepositoryEvent) payload;

            if (phase.equals(event.getEventPhase()) && event.isValidFor(dto))
            {
              merger.add(event);

              total++;
            }
          }
        }

        merger.buildEvents().stream() //
            .map(event -> this.build(publish, commit, event, source)) //
            .map(GenericEventMessage::asEventMessage) //
            .forEach(this.gateway::publish);

      }

      offset += limit;

      ProgressService.put(PROGRESS_KEY, progress.add(limit));
    }

    return total;
  }

}
