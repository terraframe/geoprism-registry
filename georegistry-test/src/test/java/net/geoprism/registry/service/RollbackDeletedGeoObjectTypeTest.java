/**
 *
 */
package net.geoprism.registry.service;

import org.commongeoregistry.adapter.constants.GeometryType;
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
import net.geoprism.registry.config.TestApplication;
import net.geoprism.registry.graph.EdgeClass;
import net.geoprism.registry.model.ServerGeoObjectIF;
import net.geoprism.registry.model.ServerGeoObjectType;
import net.geoprism.registry.service.business.RollbackEventService;
import net.geoprism.registry.test.TestGeoObjectInfo;
import net.geoprism.registry.test.TestGeoObjectTypeInfo;
import net.geoprism.registry.test.USATestData;

/**
 * Verifies that GeoObject events can be rolled back after the
 * {@link ServerGeoObjectType} of the GeoObject has been deleted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, classes = TestApplication.class)
@AutoConfigureMockMvc
@ExtendWith(InstanceTestClassExtension.class)
public class RollbackDeletedGeoObjectTypeTest extends EventDatasetTest implements InstanceTestClassListener
{
  private static final String   TYPE_CODE   = "RBDT_Type";

  private static final String   OBJECT_CODE = "RBDT_Object";

  @Autowired
  private RollbackEventService  service;

  private TestGeoObjectTypeInfo type;

  private TestGeoObjectInfo     object;

  @BeforeEach
  @Override
  @Request
  public void setUp()
  {
    // Do not create any of the default event dataset data
    USATestData.COLORADO.removeDefaultValue(testDefaultClassification.getCode());
    USATestData.COLORADO.removeDefaultValue(testCustomClassification.getCode());

    this.store.truncate();

    this.type = new TestGeoObjectTypeInfo(TYPE_CODE, GeometryType.MULTIPOLYGON, USATestData.ORG_NPS);
    this.type.apply();

    this.object = new TestGeoObjectInfo(OBJECT_CODE, this.type, USATestData.SOURCE);
  }

  @AfterEach
  @Override
  @Request
  public void tearDown()
  {
    // Safety net in case a test failed before deleting the type
    if (this.type != null)
    {
      this.type.delete();

      this.type = null;
    }

    this.object = null;

    this.store.truncate();

    testData.tearDownInstanceData();
  }

  @Test
  @Request
  public void testRollbackCreateGeoObject()
  {
    this.object.apply();

    Assertions.assertNotNull(this.gObjectService.getGeoObjectByCode(OBJECT_CODE, TYPE_CODE, false));
    Assertions.assertEquals(Long.valueOf(1), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteType();

    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertNull(ServerGeoObjectType.get(TYPE_CODE, true));
    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  @Test
  @Request
  public void testRollbackUpdatedGeoObject()
  {
    this.object.apply();

    long startIndex = this.store.createHeadToken().position().getAsLong();

    this.object.setDisplayLabel("Updated Label");
    this.object.apply();

    Assertions.assertEquals(Long.valueOf(2), this.store.size());

    deleteType();

    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertNull(ServerGeoObjectType.get(TYPE_CODE, true));
    Assertions.assertEquals(Long.valueOf(1), this.store.size());
  }

  @Test
  @Request
  public void testRollbackGeoObjectsOfExistingAndDeletedTypes()
  {
    USATestData.USA.apply();
    this.object.apply();

    Assertions.assertEquals(Long.valueOf(2), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteType();

    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    // The GeoObject whose type still exists must still be rolled back
    Assertions.assertNull(this.gObjectService.getGeoObjectByCode(USATestData.USA.getCode(), USATestData.USA.getGeoObjectType().getCode(), false));
    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  @Test
  @Request
  public void testRollbackCreateEdgeEvent_Dag()
  {
    ServerGeoObjectIF usa = USATestData.USA.apply();
    this.object.apply();

    long startIndex = this.store.createHeadToken().position().getAsLong();

    this.addDirectedAcyclicEdge(this.object, USATestData.USA);

    Assertions.assertEquals(Long.valueOf(3), this.store.size());
    Assertions.assertEquals(1, this.getEdgeCount(dagType, usa.getVertex().getRID()));

    deleteType();

    // Deleting the type deletes its GeoObjects and their edges
    Assertions.assertEquals(0, this.getEdgeCount(dagType, usa.getVertex().getRID()));

    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertNotNull(this.gObjectService.getGeoObjectByCode(USATestData.USA.getCode(), USATestData.USA.getGeoObjectType().getCode(), false));
    Assertions.assertEquals(0, this.getEdgeCount(dagType, usa.getVertex().getRID()));
    Assertions.assertEquals(Long.valueOf(2), this.store.size());
  }

  @Test
  @Request
  public void testRollbackAllEvents()
  {
    USATestData.USA.apply();
    this.object.apply();
    this.addDirectedAcyclicEdge(this.object, USATestData.USA);

    this.object.setDisplayLabel("Updated Label");
    this.object.apply();

    Assertions.assertEquals(Long.valueOf(4), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteType();

    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertNull(this.gObjectService.getGeoObjectByCode(USATestData.USA.getCode(), USATestData.USA.getGeoObjectType().getCode(), false));
    Assertions.assertNull(ServerGeoObjectType.get(TYPE_CODE, true));
    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  @Test
  @Request
  public void testRollbackRemoveParentEvent()
  {
    USATestData.USA.apply();
    ServerGeoObjectIF child = this.object.apply();

    String edgeUid = USATestData.USA.addChild(this.object, USATestData.HIER_ADMIN);
    USATestData.USA.removeChild(this.object, USATestData.HIER_ADMIN, edgeUid);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    // Re-parent the object. Rolling back this event replays the earlier create
    // and remove parent events of the object in the hierarchy.
    USATestData.USA.addChild(this.object, USATestData.HIER_ADMIN);

    Assertions.assertEquals(Long.valueOf(5), this.store.size());
    Assertions.assertEquals(1, child.getEdges(USATestData.HIER_ADMIN.getServerObject()).size());

    deleteType();

    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    // The replayed remove parent event must be skipped because the type of the
    // child no longer exists
    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertNull(ServerGeoObjectType.get(TYPE_CODE, true));
    Assertions.assertNotNull(this.gObjectService.getGeoObjectByCode(USATestData.USA.getCode(), USATestData.USA.getGeoObjectType().getCode(), false));
    Assertions.assertEquals(Long.valueOf(4), this.store.size());
  }

  private void deleteType()
  {
    this.type.delete();
    this.type = null;

    Assertions.assertNull(ServerGeoObjectType.get(TYPE_CODE, true));
  }

  /**
   * @return The number of edges of the given type connected to the given
   *         vertex
   */
  private long getEdgeCount(EdgeClass type, Object rid)
  {
    MdEdge mdEdge = type.getMdEdge();

    final GraphQuery<Long> query = new GraphQuery<Long>("SELECT COUNT(*) FROM " + mdEdge.getDbClassName() + " WHERE in = :rid OR out = :rid");
    query.setParameter("rid", rid);

    return query.getSingleResult();
  }
}
