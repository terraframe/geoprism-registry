/**
 *
 */
package net.geoprism.registry.service;

import java.util.List;

import org.commongeoregistry.adapter.constants.DefaultAttribute;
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

import com.runwaysdk.session.Request;

import net.geoprism.registry.EventDatasetTest;
import net.geoprism.registry.InstanceTestClassExtension;
import net.geoprism.registry.InstanceTestClassListener;
import net.geoprism.registry.RollbackCheckpoint;
import net.geoprism.registry.axon.event.repository.AbstractObjectEdgeEvent;
import net.geoprism.registry.axon.event.repository.BusinessObjectEventBuilder;
import net.geoprism.registry.axon.event.repository.RepositoryEvent;
import net.geoprism.registry.config.TestApplication;
import net.geoprism.registry.graph.BusinessEdgeType;
import net.geoprism.registry.graph.BusinessType;
import net.geoprism.registry.model.BusinessObject;
import net.geoprism.registry.service.business.EdgeObjectBusinessService;
import net.geoprism.registry.service.business.EventBusinessService;
import net.geoprism.registry.service.business.RollbackEventService;
import net.geoprism.registry.test.USATestData;
import net.geoprism.registry.view.BusinessEdgeTypeDTO;
import net.geoprism.registry.view.BusinessTypeDTO;

/**
 * Verifies that BusinessObject events can be rolled back after the
 * {@link BusinessType} of the BusinessObject has been deleted.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, classes = TestApplication.class)
@AutoConfigureMockMvc
@ExtendWith(InstanceTestClassExtension.class)
public class RollbackDeletedBusinessTypeTest extends EventDatasetTest implements InstanceTestClassListener
{
  private static final String       TYPE_CODE     = "RBDB_Type";

  private static final String       EDGE_CODE     = "RBDB_Edge";

  private static final String       PARENT_CODE   = "RBDB_Parent";

  private static final String       CHILD_CODE    = "RBDB_Child";

  private static final String       EXISTING_CODE = "RBDB_Existing";

  @Autowired
  private RollbackEventService      service;

  @Autowired
  private EdgeObjectBusinessService eObjectService;

  @Autowired
  private EventBusinessService      eventService;

  private BusinessType              type;

  private BusinessEdgeType          edgeType;

  @BeforeEach
  @Override
  @Request
  public void setUp()
  {
    // Do not create any of the default event dataset data
    USATestData.COLORADO.removeDefaultValue(testDefaultClassification.getCode());
    USATestData.COLORADO.removeDefaultValue(testCustomClassification.getCode());

    this.store.truncate();

    BusinessTypeDTO dto = new BusinessTypeDTO();
    dto.setCode(TYPE_CODE);
    dto.setOrganization(USATestData.ORG_PPP.getCode());
    dto.setDisplayLabel(new LocalizedValue(TYPE_CODE));

    this.type = this.bTypeService.apply(dto);
    this.bTypeService.createAttributeType(this.type, new AttributeBooleanType("testBoolean", new LocalizedValue("Test Boolean"), new LocalizedValue("Test Boolean"), false, false, false, false));

    this.edgeType = this.bEdgeService.create(BusinessEdgeTypeDTO.build(USATestData.ORG_PPP.getCode(), EDGE_CODE, new LocalizedValue(EDGE_CODE), new LocalizedValue(EDGE_CODE), TYPE_CODE, TYPE_CODE));
  }

  @AfterEach
  @Override
  @Request
  public void tearDown()
  {
    // Safety net in case a test failed before deleting the types
    this.bObjectService.getByCode(btype, EXISTING_CODE).ifPresent(this.bObjectService::delete);
    this.bEdgeService.getByCode(EDGE_CODE).ifPresent(this.bEdgeService::delete);
    this.bTypeService.getByCode(TYPE_CODE).ifPresent(this.bTypeService::delete);

    this.type = null;
    this.edgeType = null;

    this.store.truncate();

    testData.tearDownInstanceData();
  }

  @Test
  @Request
  public void testRollbackCreateBusinessObject()
  {
    newBusinessObject(this.type, PARENT_CODE);

    Assertions.assertTrue(this.bObjectService.getByCode(this.type, PARENT_CODE).isPresent());
    Assertions.assertEquals(Long.valueOf(1), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteTypes();

    rollback(startIndex);

    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  @Test
  @Request
  public void testRollbackUpdatedBusinessObject()
  {
    BusinessObject object = newBusinessObject(this.type, PARENT_CODE);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    object.setValue("testBoolean", true);
    applyBusinessObject(object, false);

    Assertions.assertEquals(Long.valueOf(2), this.store.size());

    deleteTypes();

    rollback(startIndex);

    Assertions.assertEquals(Long.valueOf(1), this.store.size());
  }

  @Test
  @Request
  public void testRollbackBusinessObjectsOfExistingAndDeletedTypes()
  {
    newBusinessObject(btype, EXISTING_CODE);
    newBusinessObject(this.type, PARENT_CODE);

    Assertions.assertEquals(Long.valueOf(2), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteTypes();

    rollback(startIndex);

    // The BusinessObject whose type still exists must still be rolled back
    Assertions.assertFalse(this.bObjectService.getByCode(btype, EXISTING_CODE).isPresent());
    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  @Test
  @Request
  public void testRollbackCreateEdgeEvent()
  {
    BusinessObject parent = newBusinessObject(this.type, PARENT_CODE);
    BusinessObject child = newBusinessObject(this.type, CHILD_CODE);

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
    BusinessObject parent = newBusinessObject(this.type, PARENT_CODE);
    BusinessObject child = newBusinessObject(this.type, CHILD_CODE);

    String edgeUid = addEdge(parent, child);

    long startIndex = this.store.createHeadToken().position().getAsLong();

    removeEdge(edgeUid);

    Assertions.assertEquals(Long.valueOf(4), this.store.size());

    deleteTypes();

    // Rolling back the remove replays the apply edge event, which must be
    // skipped because the edge type and business type no longer exist
    rollback(startIndex);

    Assertions.assertEquals(Long.valueOf(3), this.store.size());
  }

  @Test
  @Request
  public void testRollbackAllEvents()
  {
    newBusinessObject(btype, EXISTING_CODE);
    BusinessObject parent = newBusinessObject(this.type, PARENT_CODE);
    BusinessObject child = newBusinessObject(this.type, CHILD_CODE);

    String edgeUid = addEdge(parent, child);

    parent.setValue("testBoolean", true);
    applyBusinessObject(parent, false);

    removeEdge(edgeUid);

    Assertions.assertEquals(Long.valueOf(6), this.store.size());

    long startIndex = this.store.createTailToken().position().getAsLong();

    deleteTypes();

    rollback(startIndex);

    Assertions.assertFalse(this.bObjectService.getByCode(btype, EXISTING_CODE).isPresent());
    Assertions.assertEquals(Long.valueOf(0), this.store.size());
  }

  private BusinessObject newBusinessObject(BusinessType businessType, String code)
  {
    BusinessObject object = this.bObjectService.newInstance(businessType);
    object.setCode(code);
    object.setValue("testBoolean", false);
    object.setValue(DefaultAttribute.DATA_SOURCE.getName(), USATestData.SOURCE.getDataSource(), USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_END_TIME_DATE);

    return applyBusinessObject(object, true);
  }

  private String addEdge(BusinessObject parent, BusinessObject child)
  {
    BusinessObjectEventBuilder builder = new BusinessObjectEventBuilder(this.bObjectService);
    builder.setObject(child);
    builder.addParent(parent, this.edgeType, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_END_TIME_DATE, USATestData.SOURCE.getDataSource(), false);

    List<RepositoryEvent> events = builder.build();

    this.eventService.publish(events);

    String edgeUid = events.stream().filter(e -> e instanceof AbstractObjectEdgeEvent).map(e -> ( (AbstractObjectEdgeEvent) e ).getEdgeUid()).findFirst().orElseThrow();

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
    this.bEdgeService.delete(this.edgeType);
    this.edgeType = null;

    this.bTypeService.delete(this.type);
    this.type = null;

    Assertions.assertFalse(this.bEdgeService.getByCode(EDGE_CODE).isPresent());
    Assertions.assertFalse(this.bTypeService.getByCode(TYPE_CODE).isPresent());
  }

  private void rollback(long startIndex)
  {
    RollbackCheckpoint dto = new RollbackCheckpoint();
    dto.setGlobalIndex(startIndex);

    Assertions.assertDoesNotThrow(() -> this.service.rollback(dto));

    Assertions.assertFalse(this.bEdgeService.getByCode(EDGE_CODE).isPresent());
    Assertions.assertFalse(this.bTypeService.getByCode(TYPE_CODE).isPresent());
  }
}
