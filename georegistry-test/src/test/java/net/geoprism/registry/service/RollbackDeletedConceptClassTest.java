/**
 *
 */
package net.geoprism.registry.service;

import java.util.Arrays;

import org.commongeoregistry.adapter.dataaccess.LocalizedValue;
import org.commongeoregistry.adapter.metadata.AttributeBooleanType;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;

import com.runwaysdk.Pair;
import com.runwaysdk.session.Request;

import net.geoprism.registry.EventDatasetTest;
import net.geoprism.registry.InstanceTestClassExtension;
import net.geoprism.registry.InstanceTestClassListener;
import net.geoprism.registry.RollbackCheckpoint;
import net.geoprism.registry.config.TestApplication;
import net.geoprism.registry.graph.ConceptClass;
import net.geoprism.registry.graph.ConceptEdgeType;
import net.geoprism.registry.model.ConceptObject;
import net.geoprism.registry.service.business.EdgeObjectBusinessService;
import net.geoprism.registry.service.business.EventBusinessService;
import net.geoprism.registry.service.business.RollbackEventService;
import net.geoprism.registry.test.USATestData;

/**
 * Verifies that ConceptObject events can be rolled back after the
 * {@link ConceptClass} of the ConceptObject has been deleted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, classes = TestApplication.class)
@AutoConfigureMockMvc
@ExtendWith(InstanceTestClassExtension.class)
public class RollbackDeletedConceptClassTest extends EventDatasetTest implements InstanceTestClassListener
{
  private static final String       CLASS_CODE    = "RBDC_Class";

  private static final String       EDGE_CODE     = "RBDC_Edge";

  private static final String       PARENT_CODE   = "RBDC_Parent";

  private static final String       CHILD_CODE    = "RBDC_Child";

  private static final String       EXISTING_CODE = "RBDC_Existing";

  @Autowired
  private RollbackEventService      service;

  @Autowired
  private EdgeObjectBusinessService eObjectService;

  @Autowired
  private EventBusinessService      eventService;

  private ConceptClass              type;

  private ConceptEdgeType           edgeType;

  @BeforeEach
  @Override
  @Request
  public void setUp()
  {
    // Do not create any of the default event dataset data
    USATestData.COLORADO.removeDefaultValue(testDefaultClassification.getCode());
    USATestData.COLORADO.removeDefaultValue(testCustomClassification.getCode());

    this.store.truncate();

    this.type = this.cClassService.apply(this.mockConceptClass(CLASS_CODE, CLASS_CODE, CLASS_CODE));
    this.cClassService.createAttributeType(this.type, new AttributeBooleanType("testBoolean", new LocalizedValue("Test Boolean"), new LocalizedValue("Test Boolean"), false, false, false, false));

    this.edgeType = this.cEdgeTypeService.create(this.mockConceptEdge(this.type, EDGE_CODE, EDGE_CODE, EDGE_CODE));
  }

  @AfterEach
  @Override
  @Request
  public void tearDown()
  {
    // Safety net in case a test failed before deleting the types
    this.cObjectService.getByCode(cClass, EXISTING_CODE).ifPresent(this.cObjectService::delete);
    this.cEdgeTypeService.getByCode(EDGE_CODE).ifPresent(this.cEdgeTypeService::delete);
    this.cClassService.getByCode(CLASS_CODE).ifPresent(this.cClassService::delete);

    this.type = null;
    this.edgeType = null;

    this.store.truncate();

    testData.tearDownInstanceData();
  }

  @Test
  @Request
  public void testRollbackCreateConceptObject()
  {
    newConceptObject(this.type, PARENT_CODE);

    Assertions.assertTrue(this.cObjectService.getByCode(this.type, PARENT_CODE).isPresent());
    Assertions.assertEquals(Long.valueOf(1), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteTypes();

    rollback(startIndex);

    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  @Test
  @Request
  public void testRollbackUpdatedConceptObject()
  {
    ConceptObject object = newConceptObject(this.type, PARENT_CODE);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    object.setValue("testBoolean", true);
    applyConceptObject(object, false);

    Assertions.assertEquals(Long.valueOf(2), this.store.size());

    deleteTypes();

    rollback(startIndex);

    Assertions.assertEquals(Long.valueOf(1), this.store.size());
  }

  @Test
  @Request
  public void testRollbackConceptObjectsOfExistingAndDeletedClasses()
  {
    newConceptObject(cClass, EXISTING_CODE);
    newConceptObject(this.type, PARENT_CODE);

    Assertions.assertEquals(Long.valueOf(2), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteTypes();

    rollback(startIndex);

    // The ConceptObject whose class still exists must still be rolled back
    Assertions.assertFalse(this.cObjectService.getByCode(cClass, EXISTING_CODE).isPresent());
    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  @Test
  @Request
  public void testRollbackCreateEdgeEvent()
  {
    ConceptObject parent = newConceptObject(this.type, PARENT_CODE);
    ConceptObject child = newConceptObject(this.type, CHILD_CODE);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    addEdge(parent, child);

    Assertions.assertEquals(Long.valueOf(3), this.store.size());

    deleteTypes();

    rollback(startIndex);

    Assertions.assertEquals(Long.valueOf(2), this.store.size());
  }

  @Test
  @Request
  public void testRollbackRemoveEdgeEvent()
  {
    ConceptObject parent = newConceptObject(this.type, PARENT_CODE);
    ConceptObject child = newConceptObject(this.type, CHILD_CODE);

    String edgeUid = addEdge(parent, child);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    removeEdge(edgeUid);

    Assertions.assertEquals(Long.valueOf(4), this.store.size());

    deleteTypes();

    // Rolling back the remove replays the apply edge event, which must be
    // skipped because the edge type and concept class no longer exist
    rollback(startIndex);

    Assertions.assertEquals(Long.valueOf(3), this.store.size());
  }

  @Test
  @Request
  public void testRollbackAllEvents()
  {
    newConceptObject(cClass, EXISTING_CODE);
    ConceptObject parent = newConceptObject(this.type, PARENT_CODE);
    ConceptObject child = newConceptObject(this.type, CHILD_CODE);

    String edgeUid = addEdge(parent, child);

    parent.setValue("testBoolean", true);
    applyConceptObject(parent, false);

    removeEdge(edgeUid);

    Assertions.assertEquals(Long.valueOf(6), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteTypes();

    rollback(startIndex);

    Assertions.assertFalse(this.cObjectService.getByCode(cClass, EXISTING_CODE).isPresent());
    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  private ConceptObject newConceptObject(ConceptClass conceptClass, String code)
  {
    return createConceptObject(conceptClass, code, code, USATestData.SOURCE.getDataSource(), USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_END_TIME_DATE);
  }

  private String addEdge(ConceptObject parent, ConceptObject child)
  {
    String edgeUid = createConceptEdges(child, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_END_TIME_DATE, USATestData.SOURCE.getDataSource(), Arrays.asList( //
        new Pair<ConceptObject, ConceptEdgeType>(parent, this.edgeType) //
    )).get(0);

    Assertions.assertTrue(this.eObjectService.getByUid(this.edgeType, edgeUid).isPresent());

    return edgeUid;
  }

  private void removeEdge(String edgeUid)
  {
    this.eObjectService.getByUid(this.edgeType, edgeUid).ifPresentOrElse( //
        edge -> this.eventService.remove(this.edgeType, edge), //
        () -> Assertions.fail("Unable to find edge [" + edgeUid + "]"));
  }

  private void deleteTypes()
  {
    this.cEdgeTypeService.delete(this.edgeType);
    this.edgeType = null;

    this.cClassService.delete(this.type);
    this.type = null;

    Assertions.assertFalse(this.cEdgeTypeService.getByCode(EDGE_CODE).isPresent());
    Assertions.assertFalse(this.cClassService.getByCode(CLASS_CODE).isPresent());
  }

  private void rollback(long startIndex)
  {
    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertFalse(this.cEdgeTypeService.getByCode(EDGE_CODE).isPresent());
    Assertions.assertFalse(this.cClassService.getByCode(CLASS_CODE).isPresent());
  }
}
