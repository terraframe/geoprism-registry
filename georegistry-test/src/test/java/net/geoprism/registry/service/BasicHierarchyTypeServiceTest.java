/**
 *
 */
package net.geoprism.registry.service;

import java.util.List;
import java.util.Optional;

import org.junit.jupiter.api.Assertions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;

import com.google.gson.JsonArray;
import com.runwaysdk.session.Request;

import net.geoprism.registry.InstanceTestClassListener;
import net.geoprism.registry.InstanceTestClassExtension;
import net.geoprism.registry.config.TestApplication;
import net.geoprism.registry.model.RootGeoObjectType;
import net.geoprism.registry.model.ServerGeoObjectType;
import net.geoprism.registry.model.ServerHierarchyType;
import net.geoprism.registry.service.business.GeoObjectTypeBusinessServiceIF;
import net.geoprism.registry.service.business.HierarchyTypeBusinessServiceIF;
import net.geoprism.registry.test.USATestData;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.MOCK, classes = TestApplication.class)
@AutoConfigureMockMvc
@ExtendWith(InstanceTestClassExtension.class)
public class BasicHierarchyTypeServiceTest implements InstanceTestClassListener
{
  private static ServerGeoObjectType     parent;

  private static ServerGeoObjectType     child;

  private static ServerGeoObjectType     grandChild;

  @Autowired
  private GeoObjectTypeBusinessServiceIF gTypeService;

  @Autowired
  private HierarchyTypeBusinessServiceIF service;

  @Override
  @Request
  public void beforeClassSetup() throws Exception
  {
    USATestData.ORG_NPS.apply();

    parent = this.gTypeService.create(USATestData.COUNTRY.toDTO());
    child = this.gTypeService.create(USATestData.STATE.toDTO());
    grandChild = this.gTypeService.create(USATestData.DISTRICT.toDTO());

  }

  @Override
  @Request
  public void afterClassSetup() throws Exception
  {
    this.gTypeService.deleteGeoObjectType(grandChild.getCode());
    this.gTypeService.deleteGeoObjectType(child.getCode());
    this.gTypeService.deleteGeoObjectType(parent.getCode());

    USATestData.ORG_NPS.delete();
  }

  @Test
  @Request
  public void testCreateDeleteHierarchyType()
  {
    ServerHierarchyType hierarchyType = this.service.createHierarchyType(USATestData.HIER_ADMIN.toDTO());

    try
    {
      Optional<ServerHierarchyType> test = this.service.get(hierarchyType.getCode());

      Assertions.assertTrue(test.isPresent());
    }
    finally
    {
      this.service.delete(hierarchyType);
    }
  }

  @Test
  @Request
  public void testAddChildToRoot()
  {
    ServerHierarchyType hierarchyType = this.service.createHierarchyType(USATestData.HIER_ADMIN.toDTO());

    try
    {
      this.service.addToHierarchy(hierarchyType, RootGeoObjectType.INSTANCE, parent);

      List<ServerGeoObjectType> roots = this.service.getDirectRootNodes(hierarchyType);

      Assertions.assertEquals(1, roots.size());
    }
    finally
    {
      this.service.delete(hierarchyType);
    }
  }

  @Test
  @Request
  public void testAddGrandChild()
  {
    ServerHierarchyType hierarchyType = this.service.createHierarchyType(USATestData.HIER_ADMIN.toDTO());

    try
    {
      this.service.addToHierarchy(hierarchyType, RootGeoObjectType.INSTANCE, parent);
      this.service.addToHierarchy(hierarchyType, parent, child);
      this.service.addToHierarchy(hierarchyType, child, grandChild);

      List<ServerGeoObjectType> children = this.service.getChildren(hierarchyType, parent);

      Assertions.assertEquals(1, children.size());

      Assertions.assertEquals(child, children.get(0));

      JsonArray results = this.service.getHierarchiesForType(grandChild.getCode(), false);

      Assertions.assertEquals(1, results.size());
    }
    finally
    {
      this.service.delete(hierarchyType);
    }
  }
}
