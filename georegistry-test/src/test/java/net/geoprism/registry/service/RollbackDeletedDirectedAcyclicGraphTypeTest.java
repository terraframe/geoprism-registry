/**
 *
 */
package net.geoprism.registry.service;

import java.util.UUID;

import org.commongeoregistry.adapter.dataaccess.LocalizedValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import com.runwaysdk.business.graph.GraphQuery;
import com.runwaysdk.session.Request;
import com.runwaysdk.system.metadata.MdEdge;

import net.geoprism.registry.EventDatasetTest;
import net.geoprism.registry.InstanceTestClassExtension;
import net.geoprism.registry.InstanceTestClassListener;
import net.geoprism.registry.RollbackCheckpoint;
import net.geoprism.registry.axon.event.repository.ServerGeoObjectEventBuilder;
import net.geoprism.registry.config.TestApplication;
import net.geoprism.registry.etl.upload.ImportConfiguration.ImportStrategy;
import net.geoprism.registry.graph.DirectedAcyclicGraphType;
import net.geoprism.registry.graph.EdgeClass;
import net.geoprism.registry.service.business.EdgeObjectBusinessService;
import net.geoprism.registry.service.business.EventBusinessService;
import net.geoprism.registry.service.business.RollbackEventService;
import net.geoprism.registry.test.TestGeoObjectInfo;
import net.geoprism.registry.test.USATestData;

/**
 * Verifies that GeoObject edge events can be rolled back after the
 * {@link DirectedAcyclicGraphType} of the edge has been deleted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, classes = TestApplication.class)
@AutoConfigureMockMvc
@ExtendWith(InstanceTestClassExtension.class)
public class RollbackDeletedDirectedAcyclicGraphTypeTest extends EventDatasetTest implements InstanceTestClassListener
{
  private static final String       DAG_CODE = "RBDD_Dag";

  @Autowired
  private RollbackEventService      service;

  @Autowired
  private EdgeObjectBusinessService eObjectService;

  @Autowired
  private EventBusinessService      eventService;

  private DirectedAcyclicGraphType  type;

  @BeforeEach
  @Override
  @Request
  public void setUp()
  {
    // Do not create any of the default event dataset data
    USATestData.COLORADO.removeDefaultValue(testDefaultClassification.getCode());
    USATestData.COLORADO.removeDefaultValue(testCustomClassification.getCode());

    this.store.truncate();

    this.type = this.dagService.create(DAG_CODE, new LocalizedValue(DAG_CODE), new LocalizedValue(DAG_CODE), 0L);
  }

  @AfterEach
  @Override
  @Request
  public void tearDown()
  {
    // Safety net in case a test failed before deleting the graph type
    this.dagService.getByCode(DAG_CODE).ifPresent(this.dagService::delete);

    this.type = null;

    this.store.truncate();

    testData.tearDownInstanceData();
  }

  @Test
  @Request
  public void testRollbackCreateEdgeEvent()
  {
    USATestData.USA.apply();
    USATestData.COLORADO.apply();

    long startIndex = this.store.createHeadToken().position().getAsLong();

    this.addEdge(this.type, USATestData.COLORADO, USATestData.USA, UUID.randomUUID().toString());

    Assertions.assertEquals(Long.valueOf(3), this.store.size());
    Assertions.assertEquals(1, this.getEdgeCount(this.type));

    deleteType();

    rollback(startIndex);

    assertGeoObjectExists(USATestData.USA);
    assertGeoObjectExists(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(2), this.store.size());
  }

  @Test
  @Request
  public void testRollbackRemoveEdgeEvent()
  {
    USATestData.USA.apply();
    USATestData.COLORADO.apply();

    String edgeUid = this.addEdge(this.type, USATestData.COLORADO, USATestData.USA, UUID.randomUUID().toString());

    long startIndex = this.store.createHeadToken().position().getAsLong();

    this.removeEdge(this.type, edgeUid);

    Assertions.assertEquals(Long.valueOf(4), this.store.size());
    Assertions.assertEquals(0, this.getEdgeCount(this.type));

    deleteType();

    // Rolling back the remove replays the apply edge event, which must be
    // skipped because the graph type no longer exists
    rollback(startIndex);

    assertGeoObjectExists(USATestData.USA);
    assertGeoObjectExists(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(3), this.store.size());
  }

  @Test
  @Request
  public void testRollbackRecreatedEdgeEvent()
  {
    USATestData.USA.apply();
    USATestData.COLORADO.apply();

    String edgeUid = this.addEdge(this.type, USATestData.COLORADO, USATestData.USA, UUID.randomUUID().toString());
    this.removeEdge(this.type, edgeUid);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    // Recreate the edge with the same uid. Rolling back this event removes the
    // edge and replays the earlier apply and remove edge events.
    this.addEdge(this.type, USATestData.COLORADO, USATestData.USA, edgeUid);

    Assertions.assertEquals(Long.valueOf(5), this.store.size());
    Assertions.assertEquals(1, this.getEdgeCount(this.type));

    deleteType();

    rollback(startIndex);

    assertGeoObjectExists(USATestData.USA);
    assertGeoObjectExists(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(4), this.store.size());
  }

  @Test
  @Request
  public void testRollbackEdgeEventsOfExistingAndDeletedGraphTypes()
  {
    USATestData.USA.apply();
    USATestData.COLORADO.apply();

    long startIndex = this.store.createHeadToken().position().getAsLong();

    this.addEdge(this.type, USATestData.COLORADO, USATestData.USA, UUID.randomUUID().toString());
    this.addEdge(dagType, USATestData.COLORADO, USATestData.USA, UUID.randomUUID().toString());

    Assertions.assertEquals(Long.valueOf(4), this.store.size());
    Assertions.assertEquals(1, this.getEdgeCount(dagType));

    deleteType();

    rollback(startIndex);

    // The edge of the graph type which still exists must still be rolled back
    Assertions.assertEquals(0, this.getEdgeCount(dagType));

    assertGeoObjectExists(USATestData.USA);
    assertGeoObjectExists(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(2), this.store.size());
  }

  @Test
  @Request
  public void testRollbackAllEvents()
  {
    USATestData.USA.apply();
    USATestData.CANADA.apply();
    USATestData.COLORADO.apply();

    String edgeUid = this.addEdge(this.type, USATestData.COLORADO, USATestData.USA, UUID.randomUUID().toString());
    this.removeEdge(this.type, edgeUid);
    this.addEdge(this.type, USATestData.COLORADO, USATestData.CANADA, UUID.randomUUID().toString());

    Assertions.assertEquals(Long.valueOf(6), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteType();

    rollback(startIndex);

    assertGeoObjectDoesNotExist(USATestData.USA);
    assertGeoObjectDoesNotExist(USATestData.CANADA);
    assertGeoObjectDoesNotExist(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  private String addEdge(DirectedAcyclicGraphType graphType, TestGeoObjectInfo source, TestGeoObjectInfo target, String edgeUid)
  {
    ServerGeoObjectEventBuilder builder = new ServerGeoObjectEventBuilder(this.gObjectService);
    builder.setObject(source.getServerObject());
    builder.addEdge(target.getServerObject(), graphType, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_END_TIME_DATE, edgeUid, USATestData.SOURCE.getDataSource(), ImportStrategy.NEW_ONLY, false);

    this.eventService.publish(builder.build());

    return edgeUid;
  }

  private void removeEdge(DirectedAcyclicGraphType graphType, String edgeUid)
  {
    this.eObjectService.getByUid(graphType, edgeUid).ifPresentOrElse( //
        edge -> this.eventService.remove(graphType, edge), //
        () -> Assertions.fail("Unable to find edge [" + edgeUid + "]"));
  }

  private void deleteType()
  {
    this.dagService.delete(this.type);
    this.type = null;

    Assertions.assertFalse(this.dagService.getByCode(DAG_CODE).isPresent());
  }

  private void rollback(long startIndex)
  {
    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertFalse(this.dagService.getByCode(DAG_CODE).isPresent());
  }

  private void assertGeoObjectExists(TestGeoObjectInfo info)
  {
    Assertions.assertNotNull(this.gObjectService.getGeoObjectByCode(info.getCode(), info.getGeoObjectType().getCode(), false));
  }

  private void assertGeoObjectDoesNotExist(TestGeoObjectInfo info)
  {
    Assertions.assertNull(this.gObjectService.getGeoObjectByCode(info.getCode(), info.getGeoObjectType().getCode(), false));
  }

  /**
   * @return The number of edges of the given graph type connected to
   *         {@link USATestData#COLORADO}
   */
  private long getEdgeCount(EdgeClass graphType)
  {
    MdEdge mdEdge = graphType.getMdEdge();
    Object rid = USATestData.COLORADO.getServerObject().getVertex().getRID();

    final GraphQuery<Long> query = new GraphQuery<Long>("SELECT COUNT(*) FROM " + mdEdge.getDbClassName() + " WHERE in = :rid OR out = :rid");
    query.setParameter("rid", rid);

    return query.getSingleResult();
  }
}
