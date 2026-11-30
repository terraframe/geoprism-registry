/**
 *
 */
package net.geoprism.registry.service;

import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

import org.apache.commons.io.FileUtils;
import org.commongeoregistry.adapter.dataaccess.LocalizedValue;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import com.runwaysdk.session.Request;

import net.geoprism.registry.InstanceTestClassExtension;
import net.geoprism.registry.USADatasetTest;
import net.geoprism.registry.config.TestApplication;
import net.geoprism.registry.conversion.LocalizedValueConverter;
import net.geoprism.registry.graph.BusinessEdgeType;
import net.geoprism.registry.graph.BusinessType;
import net.geoprism.registry.graph.DirectedAcyclicGraphType;
import net.geoprism.registry.graph.UndirectedGraphType;
import net.geoprism.registry.graph.transition.Transition;
import net.geoprism.registry.graph.transition.Transition.TransitionImpact;
import net.geoprism.registry.graph.transition.Transition.TransitionType;
import net.geoprism.registry.graph.transition.TransitionEvent;
import net.geoprism.registry.model.BusinessObject;
import net.geoprism.registry.model.EdgeDirection;
import net.geoprism.registry.model.ServerGeoObjectIF;
import net.geoprism.registry.model.ServerParentGraphNode;
import net.geoprism.registry.model.ServerParentTreeNode;
import net.geoprism.registry.model.graph.VertexComponent;
import net.geoprism.registry.service.business.BulkImportExportBusinessServiceIF;
import net.geoprism.registry.model.AuthorityType;
import net.geoprism.registry.model.DataSourceDTO;
import net.geoprism.registry.model.GovernanceLevel;
import net.geoprism.registry.model.MetadataProfile;
import net.geoprism.registry.model.SourceAuthorityDTO;
import net.geoprism.registry.service.business.BulkExportSection;
import net.geoprism.registry.service.business.DataSourceBusinessServiceIF;
import net.geoprism.registry.service.business.SourceAuthorityBusinessServiceIF;
import net.geoprism.registry.service.business.BusinessEdgeTypeBusinessServiceIF;
import net.geoprism.registry.service.business.BusinessObjectBusinessServiceIF;
import net.geoprism.registry.service.business.BusinessTypeBusinessServiceIF;
import net.geoprism.registry.service.business.DirectedAcyclicGraphTypeBusinessServiceIF;
import net.geoprism.registry.service.business.GPRTransitionBusinessService;
import net.geoprism.registry.service.business.GPRTransitionEventBusinessService;
import net.geoprism.registry.service.business.GeoObjectBusinessServiceIF;
import net.geoprism.registry.service.business.ServiceFactory;
import net.geoprism.registry.service.business.UndirectedGraphTypeBusinessServiceIF;
import net.geoprism.registry.test.TestDataSet;
import net.geoprism.registry.test.USATestData;
import net.geoprism.registry.view.BusinessEdgeTypeDTO;
import net.geoprism.registry.view.BusinessTypeDTO;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, classes = TestApplication.class)
@AutoConfigureMockMvc
@ExtendWith(InstanceTestClassExtension.class)
@Disabled
public class BulkImportExportServiceTest extends USADatasetTest
{
  protected static DirectedAcyclicGraphType         dagType;

  protected static UndirectedGraphType              ugType;

  private static BusinessType                       bType;

  private static BusinessEdgeType                   bEdgeType;

  private static BusinessEdgeType                   bGeoEdgeType;

  private static BusinessObject                     boParent;

  private static BusinessObject                     boChild;

  private static TransitionEvent                    event;

  private static Transition                         transition;

  @Autowired
  private BulkImportExportBusinessServiceIF         service;

  @Autowired
  private UndirectedGraphTypeBusinessServiceIF      ugTypeService;

  @Autowired
  private DirectedAcyclicGraphTypeBusinessServiceIF dagTypeService;

  @Autowired
  private BusinessTypeBusinessServiceIF             bTypeService;

  @Autowired
  private BusinessEdgeTypeBusinessServiceIF         bEdgeService;

  @Autowired
  private BusinessObjectBusinessServiceIF           bObjectService;

  @Autowired
  private GeoObjectBusinessServiceIF                gObjectService;

  @Autowired
  private GPRTransitionEventBusinessService         teService;

  @Autowired
  private SourceAuthorityBusinessServiceIF          authorityService;

  @Autowired
  private DataSourceBusinessServiceIF               sourceService;

  @Autowired
  private GPRTransitionBusinessService              tService;

  @Override
  @Request
  public void beforeClassSetup() throws Exception
  {
    super.beforeClassSetup();

    dagType = this.dagTypeService.create("TEST_DAG", new LocalizedValue("TEST_DAG"), new LocalizedValue("TEST_DAG"), 0L);
    ugType = this.ugTypeService.create("TEST_UG", new LocalizedValue("TEST_UG"), new LocalizedValue("TEST_UG"), 0L);

    BusinessTypeDTO object = new BusinessTypeDTO();
    object.setCode("TEST_BO");
    object.setOrganization(USATestData.ORG_NPS.getCode());
    object.setDisplayLabel(new LocalizedValue("TEST_BO"));

    bType = this.bTypeService.apply(object);

    String code = "TEST_EDGE";
    LocalizedValue label = new LocalizedValue("Test Edge");
    LocalizedValue description = new LocalizedValue("Test Edge Description");

    bEdgeType = this.bEdgeService.create(BusinessEdgeTypeDTO.build(USATestData.ORG_NPS.getCode(), code, label, description, bType.getCode(), bType.getCode()));
    bGeoEdgeType = this.bEdgeService.create(BusinessEdgeTypeDTO.build(USATestData.ORG_NPS.getCode(), "GEO_EDGE", new LocalizedValue("Geo Edge"), new LocalizedValue("Geo Edge"), bType.getCode(), BusinessEdgeTypeDTO.GEO_OBJECT_TYPE));
  }

  @Override
  @Request
  public void afterClassSetup() throws Exception
  {
    try
    {

      if (dagType != null)
      {
        this.dagTypeService.getByCode(dagType.getCode()).ifPresent(this.dagTypeService::delete);
      }

      if (ugType != null)
      {
        this.ugTypeService.getByCode(ugType.getCode()).ifPresent(this.ugTypeService::delete);
      }

      if (bEdgeType != null)
      {
        this.bEdgeService.delete(this.bEdgeService.getByCodeOrThrow(bEdgeType.getCode()));
      }

      if (bGeoEdgeType != null)
      {
        this.bEdgeService.delete(this.bEdgeService.getByCodeOrThrow(bGeoEdgeType.getCode()));
      }

      if (bType != null)
      {
        this.bTypeService.getByCode(bType.getCode()).ifPresent(this.bTypeService::delete);
      }
    }
    catch (Exception e)
    {

    }

    super.afterClassSetup();
  }

  @BeforeEach
  @Request
  public void setUp()
  {
    testData.setUpInstanceData();

    testData.logIn(USATestData.USER_NPS_RA);

    ServerGeoObjectIF child = USATestData.CANADA.getServerObject();

    child.addGraphParent(USATestData.USA.getServerObject(), dagType, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_OVER_TIME_DATE, UUID.randomUUID().toString(), USATestData.SOURCE.getDataSource(), true);
    child.addGraphParent(USATestData.MEXICO.getServerObject(), ugType, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_OVER_TIME_DATE, UUID.randomUUID().toString(), USATestData.SOURCE.getDataSource(), true);

    boParent = this.bObjectService.newInstance(bType);
    boParent.setCode("BoParent");
    this.bObjectService.apply(boParent);

    boChild = this.bObjectService.newInstance(bType);
    boChild.setCode("BoChild");
    this.bObjectService.apply(boChild);

    this.bObjectService.addChild(boParent, bEdgeType, boChild, UUID.randomUUID().toString(), USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.SOURCE.getDataSource());

    this.bObjectService.addParent(boChild, bGeoEdgeType, USATestData.COLORADO.getServerObject(), UUID.randomUUID().toString(), USATestData.DEFAULT_OVER_TIME_DATE, USATestData.DEFAULT_OVER_TIME_DATE, USATestData.SOURCE.getDataSource());

    TransitionEvent event = new TransitionEvent();

    LocalizedValueConverter.populate(event, TransitionEvent.DESCRIPTION, new LocalizedValue("Test"));
    event.setEventDate(USATestData.DEFAULT_OVER_TIME_DATE);
    event.setBeforeTypeCode(USATestData.DISTRICT.getCode());
    event.setBeforeTypeOrgCode(USATestData.DISTRICT.getOrganization().getCode());
    event.setAfterTypeCode(USATestData.STATE.getCode());
    event.setAfterTypeOrgCode(USATestData.STATE.getOrganization().getCode());

    teService.apply(event);

    transition = teService.addTransition(event, USATestData.CO_D_ONE.getServerObject(), USATestData.COLORADO.getServerObject(), TransitionType.UPGRADE, TransitionImpact.FULL);
  }

  @AfterEach
  @Request
  public void tearDown()
  {
    try
    {
      if (event != null)
      {
        this.teService.delete(event);
      }

      if (boChild != null)
      {
        this.bObjectService.delete(boChild);
      }

      if (boParent != null)
      {
        this.bObjectService.delete(boParent);
      }
    }
    catch (Exception e)
    {

    }

    testData.logOut();

    testData.tearDownInstanceData();
  }

  @Test
  public void testImportAndExport() throws Exception
  {
    File file = File.createTempFile("gpr-dump", ".zip");

    try
    {
      TestDataSet.executeRequestAsUser(USATestData.USER_ADMIN, () -> {
        try
        {

          this.service.createExport(file);

          Assertions.assertTrue(file.exists());

          this.service.deleteData();

          this.service.importData(new FileInputStream(file));

          // Reload all of the cached test objects
          dagType = this.dagTypeService.getByCode(dagType.getCode()).get();
          ugType = this.ugTypeService.getByCode(ugType.getCode()).get();
          bEdgeType = this.bEdgeService.getByCodeOrThrow(bEdgeType.getCode());
          bType = this.bTypeService.getByCodeOrThrow(bType.getCode());

          testData.clearCachedData();

          ServerGeoObjectIF geoObject = USATestData.COLORADO.getServerObject();

          Assertions.assertNotNull(geoObject);

          // Test hierarchy edge data
          ServerParentTreeNode node = this.gObjectService.getParentGeoObjects(geoObject, USATestData.HIER_ADMIN.getServerObject(), null, false, true, USATestData.DEFAULT_OVER_TIME_DATE);

          Assertions.assertNotNull(node.getGeoObject().getCode(), geoObject.getCode());

          List<ServerParentTreeNode> parents = node.getParents();

          Assertions.assertEquals(1, parents.size());
          Assertions.assertNotNull(parents.get(0).getGeoObject().getCode(), USATestData.USA.getCode());

          // Test directed graph edges
          geoObject = USATestData.CANADA.getServerObject();

          ServerParentGraphNode graphNode = geoObject.getGraphParents(dagType, false, USATestData.DEFAULT_OVER_TIME_DATE);
          List<ServerParentGraphNode> graphParents = graphNode.getParents();

          Assertions.assertEquals(1, graphParents.size());
          Assertions.assertNotNull(parents.get(0).getGeoObject().getCode(), USATestData.USA.getCode());

          // Test undirected graph edges
          graphNode = geoObject.getGraphParents(ugType, false, USATestData.DEFAULT_OVER_TIME_DATE);
          graphParents = graphNode.getParents();

          Assertions.assertEquals(1, graphParents.size());
          Assertions.assertNotNull(parents.get(0).getGeoObject().getCode(), USATestData.MEXICO.getCode());

          // Validate Business Objects were imported
          boParent = this.bObjectService.getByCode(bType, "BoParent").orElse(null);
          boChild = this.bObjectService.getByCode(bType, "BoChild").orElse(null);

          Assertions.assertNotNull(boParent);
          Assertions.assertNotNull(boChild);

          // Validate Business Edges
          List<VertexComponent> children = this.bObjectService.getChildren(boParent, bEdgeType, USATestData.DEFAULT_OVER_TIME_DATE);

          Assertions.assertEquals(1, children.size());
          Assertions.assertEquals(boChild.getCode(), children.get(0).getCode());

          // Validate Business-GeoObject edges
          List<VertexComponent> geoObjects = this.bObjectService.getParents(boChild, bGeoEdgeType, USATestData.DEFAULT_OVER_TIME_DATE);

          Assertions.assertEquals(1, geoObjects.size());

          // Validate the transition event
          List<TransitionEvent> events = this.teService.getAll(USATestData.DISTRICT.getServerObject());

          Assertions.assertEquals(1, events.size());

          TransitionEvent test = events.get(0);

          List<Transition> transitions = this.teService.getTransitions(test);

          Assertions.assertEquals(1, transitions.size());
        }
        finally
        {
          ServiceFactory.getGraphRepoService().refreshMetadataCache();
        }
      });
    }
    finally
    {
      FileUtils.deleteQuietly(file);
    }
  }

  @Test
  public void testExportSelectedSections() throws Exception
  {
    File file = File.createTempFile("gpr-dump", ".zip");

    try
    {
      TestDataSet.executeRequestAsUser(USATestData.USER_ADMIN, () -> {
        this.service.createExport(file, EnumSet.of(BulkExportSection.ORGANIZATIONS, BulkExportSection.USERS));
      });

      Set<String> folders = new HashSet<String>();

      try (ZipFile zip = new ZipFile(file))
      {
        zip.stream().map(ZipEntry::getName).filter(name -> name.contains("/")).forEach(name -> folders.add(name.substring(0, name.indexOf('/'))));
      }

      Assertions.assertEquals(Set.of("organizations", "users"), folders);
    }
    finally
    {
      FileUtils.deleteQuietly(file);
    }
  }

  @Test
  public void testExportImportDataSources() throws Exception
  {
    final String authorityCode = "BULK_TEST_AUTHORITY";
    final String sourceCode = "BULK_TEST_SOURCE";

    File file = File.createTempFile("gpr-dump", ".zip");

    try
    {
      TestDataSet.executeRequestAsUser(USATestData.USER_ADMIN, () -> {
        SourceAuthorityDTO authority = new SourceAuthorityDTO();
        authority.setCode(authorityCode);
        authority.setLabel(new LocalizedValue("Bulk test authority"));
        authority.setDescription(new LocalizedValue("Bulk test authority description"));
        authority.setAuthorityType(AuthorityType.GOVERNMENT);
        this.authorityService.apply(authority);

        DataSourceDTO source = new DataSourceDTO();
        source.setCode(sourceCode);
        source.setLabel(new LocalizedValue("Bulk test source"));
        source.setDescription(new LocalizedValue("Bulk test source description"));
        source.setUri("terraframe.com#data/bulk-test");
        source.setGovernanceLevel(GovernanceLevel.OFFICIAL);
        source.setMetadataProfile(MetadataProfile.DCAT);
        source.setAuthority(authorityCode);
        this.sourceService.apply(source);

        this.service.createExport(file, EnumSet.of(BulkExportSection.DATA_SOURCES));

        // Remove them so the import has to recreate them
        this.sourceService.delete(this.sourceService.getByCode(sourceCode).orElseThrow());
        this.authorityService.delete(this.authorityService.getByCode(authorityCode).orElseThrow());

        Assertions.assertTrue(this.sourceService.getByCode(sourceCode).isEmpty());

        this.service.importData(new FileInputStream(file));

        SourceAuthorityDTO importedAuthority = this.authorityService.toDTO(this.authorityService.getByCode(authorityCode).orElseThrow());
        Assertions.assertEquals("Bulk test authority", importedAuthority.getLabel().getValue());
        Assertions.assertEquals(AuthorityType.GOVERNMENT, importedAuthority.getAuthorityType());

        DataSourceDTO importedSource = this.sourceService.toDTO(this.sourceService.getByCode(sourceCode).orElseThrow());
        Assertions.assertEquals("Bulk test source", importedSource.getLabel().getValue());
        Assertions.assertEquals("terraframe.com#data/bulk-test", importedSource.getUri());
        Assertions.assertEquals(GovernanceLevel.OFFICIAL, importedSource.getGovernanceLevel());
        Assertions.assertEquals(MetadataProfile.DCAT, importedSource.getMetadataProfile());
        Assertions.assertEquals(authorityCode, importedSource.getAuthority());

        // Importing again updates the existing records instead of duplicating them
        this.service.importData(new FileInputStream(file));

        Assertions.assertEquals(1, this.sourceService.getAll().stream().filter(s -> s.getCode().equals(sourceCode)).count());
      });
    }
    finally
    {
      TestDataSet.executeRequestAsUser(USATestData.USER_ADMIN, () -> {
        this.sourceService.getByCode(sourceCode).ifPresent(this.sourceService::delete);
        this.authorityService.getByCode(authorityCode).ifPresent(this.authorityService::delete);
      });

      FileUtils.deleteQuietly(file);
    }
  }

  @Test
  public void testParseSections()
  {
    Assertions.assertEquals(BulkExportSection.all(), BulkExportSection.parse(null));
    Assertions.assertEquals(BulkExportSection.all(), BulkExportSection.parse(List.of()));
    Assertions.assertEquals(EnumSet.of(BulkExportSection.GEO_OBJECTS, BulkExportSection.USERS), BulkExportSection.parse(List.of("geo_objects", " USERS ")));
    Assertions.assertThrows(IllegalArgumentException.class, () -> BulkExportSection.parse(List.of("NOT_A_SECTION")));
  }

}
