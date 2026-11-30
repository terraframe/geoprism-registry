/**
 *
 */
package net.geoprism.registry.service;

import java.util.SortedSet;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import com.runwaysdk.business.graph.EdgeObject;
import com.runwaysdk.session.Request;

import net.geoprism.registry.EventDatasetTest;
import net.geoprism.registry.InstanceTestClassExtension;
import net.geoprism.registry.InstanceTestClassListener;
import net.geoprism.registry.RollbackCheckpoint;
import net.geoprism.registry.config.TestApplication;
import net.geoprism.registry.model.ServerGeoObjectIF;
import net.geoprism.registry.model.ServerHierarchyType;
import net.geoprism.registry.service.business.HierarchyTypeBusinessServiceIF;
import net.geoprism.registry.service.business.RollbackEventService;
import net.geoprism.registry.test.TestGeoObjectInfo;
import net.geoprism.registry.test.TestHierarchyTypeInfo;
import net.geoprism.registry.test.USATestData;

/**
 * Verifies that GeoObject parent events can be rolled back after the
 * {@link ServerHierarchyType} of the parent edge has been deleted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, classes = TestApplication.class)
@AutoConfigureMockMvc
@ExtendWith(InstanceTestClassExtension.class)
public class RollbackDeletedHierarchyTypeTest extends EventDatasetTest implements InstanceTestClassListener
{
  private static final String            HIERARCHY_CODE = "RBDH_Hierarchy";

  @Autowired
  private RollbackEventService           service;

  @Autowired
  private HierarchyTypeBusinessServiceIF hierarchyService;

  private TestHierarchyTypeInfo          hierarchy;

  @BeforeEach
  @Override
  @Request
  public void setUp()
  {
    // Do not create any of the default event dataset data
    USATestData.COLORADO.removeDefaultValue(testDefaultClassification.getCode());
    USATestData.COLORADO.removeDefaultValue(testCustomClassification.getCode());

    this.store.truncate();

    this.hierarchy = new TestHierarchyTypeInfo(HIERARCHY_CODE, "Rollback Deleted Hierarchy", USATestData.ORG_NPS);
    this.hierarchy.apply();
    this.hierarchy.setRoot(USATestData.COUNTRY);

    USATestData.COUNTRY.addChild(USATestData.STATE, this.hierarchy);
  }

  @AfterEach
  @Override
  @Request
  public void tearDown()
  {
    // Safety net in case a test failed before deleting the hierarchy
    if (this.hierarchy != null)
    {
      this.hierarchy.delete();

      this.hierarchy = null;
    }

    this.store.truncate();

    testData.tearDownInstanceData();
  }

  @Test
  @Request
  public void testRollbackCreateParentEvent()
  {
    USATestData.USA.apply();
    ServerGeoObjectIF child = USATestData.COLORADO.apply();

    long startIndex = this.store.createHeadToken().position().getAsLong();

    USATestData.USA.addChild(USATestData.COLORADO, this.hierarchy);

    Assertions.assertEquals(Long.valueOf(3), this.store.size());
    Assertions.assertEquals(1, child.getEdges(this.hierarchy.getServerObject()).size());

    deleteHierarchy();

    rollback(startIndex);

    assertGeoObjectExists(USATestData.USA);
    assertGeoObjectExists(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(2), this.store.size());
  }

  @Test
  @Request
  public void testRollbackRemoveParentEvent()
  {
    USATestData.USA.apply();
    ServerGeoObjectIF child = USATestData.COLORADO.apply();

    String edgeUid = USATestData.USA.addChild(USATestData.COLORADO, this.hierarchy);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    USATestData.USA.removeChild(USATestData.COLORADO, this.hierarchy, edgeUid);

    Assertions.assertEquals(Long.valueOf(4), this.store.size());
    Assertions.assertEquals(0, child.getEdges(this.hierarchy.getServerObject()).size());

    deleteHierarchy();

    // Rolling back the remove replays the create parent event, which must be
    // skipped because the hierarchy no longer exists
    rollback(startIndex);

    assertGeoObjectExists(USATestData.USA);
    assertGeoObjectExists(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(3), this.store.size());
  }

  @Test
  @Request
  public void testRollbackUpdateParentEvent()
  {
    USATestData.USA.apply();
    USATestData.CANADA.apply();
    ServerGeoObjectIF child = USATestData.COLORADO.apply();

    String edgeUid = USATestData.USA.addChild(USATestData.COLORADO, this.hierarchy);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    USATestData.COLORADO.updateParent(USATestData.CANADA, this.hierarchy, edgeUid, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_END_TIME_DATE);

    Assertions.assertEquals(Long.valueOf(5), this.store.size());

    SortedSet<EdgeObject> edges = child.getEdges(this.hierarchy.getServerObject());

    Assertions.assertEquals(1, edges.size());
    Assertions.assertEquals(USATestData.CANADA.getServerObject().getRunwayId(), edges.first().getParent().getOid());

    deleteHierarchy();

    rollback(startIndex);

    assertGeoObjectExists(USATestData.USA);
    assertGeoObjectExists(USATestData.CANADA);
    assertGeoObjectExists(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(4), this.store.size());
  }

  @Test
  @Request
  public void testRollbackParentEventsOfExistingAndDeletedHierarchies()
  {
    USATestData.USA.apply();
    ServerGeoObjectIF child = USATestData.COLORADO.apply();

    long startIndex = this.store.createHeadToken().position().getAsLong();

    USATestData.USA.addChild(USATestData.COLORADO, this.hierarchy);
    USATestData.USA.addChild(USATestData.COLORADO, USATestData.HIER_ADMIN);

    Assertions.assertEquals(Long.valueOf(4), this.store.size());
    Assertions.assertEquals(1, child.getEdges(USATestData.HIER_ADMIN.getServerObject()).size());

    deleteHierarchy();

    rollback(startIndex);

    // The edge of the hierarchy which still exists must still be rolled back
    ServerGeoObjectIF test = this.gObjectService.getGeoObjectByCode(USATestData.COLORADO.getCode(), USATestData.COLORADO.getGeoObjectType().getCode(), false);

    Assertions.assertNotNull(test);
    Assertions.assertEquals(0, test.getEdges(USATestData.HIER_ADMIN.getServerObject()).size());

    Assertions.assertEquals(Long.valueOf(2), this.store.size());
  }

  @Test
  @Request
  public void testRollbackAllEvents()
  {
    USATestData.USA.apply();
    USATestData.CANADA.apply();
    USATestData.COLORADO.apply();

    String edgeUid = USATestData.USA.addChild(USATestData.COLORADO, this.hierarchy);
    USATestData.COLORADO.updateParent(USATestData.CANADA, this.hierarchy, edgeUid, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_END_TIME_DATE);
    USATestData.CANADA.removeChild(USATestData.COLORADO, this.hierarchy, edgeUid);

    Assertions.assertEquals(Long.valueOf(6), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteHierarchy();

    rollback(startIndex);

    assertGeoObjectDoesNotExist(USATestData.USA);
    assertGeoObjectDoesNotExist(USATestData.CANADA);
    assertGeoObjectDoesNotExist(USATestData.COLORADO);

    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  private void deleteHierarchy()
  {
    this.hierarchy.delete();
    this.hierarchy = null;

    Assertions.assertFalse(this.hierarchyService.get(HIERARCHY_CODE).isPresent());
  }

  private void rollback(long startIndex)
  {
    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertFalse(this.hierarchyService.get(HIERARCHY_CODE).isPresent());
  }

  private void assertGeoObjectExists(TestGeoObjectInfo info)
  {
    Assertions.assertNotNull(this.gObjectService.getGeoObjectByCode(info.getCode(), info.getGeoObjectType().getCode(), false));
  }

  private void assertGeoObjectDoesNotExist(TestGeoObjectInfo info)
  {
    Assertions.assertNull(this.gObjectService.getGeoObjectByCode(info.getCode(), info.getGeoObjectType().getCode(), false));
  }
}
