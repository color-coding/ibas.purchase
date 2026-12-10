package org.colorcoding.ibas.purchase.test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;

import org.colorcoding.ibas.approvalprocess.bo.approvalrequest.ApprovalRequest;
import org.colorcoding.ibas.approvalprocess.bo.approvalrequest.IApprovalRequest;
import org.colorcoding.ibas.approvalprocess.bo.approvaltemplate.ApprovalTemplate;
import org.colorcoding.ibas.approvalprocess.bo.approvaltemplate.IApprovalTemplate;
import org.colorcoding.ibas.approvalprocess.bo.approvaltemplate.IApprovalTemplateStep;
import org.colorcoding.ibas.approvalprocess.bo.approvaltemplate.IApprovalTemplateStepCondition;
import org.colorcoding.ibas.approvalprocess.bo.approvaltemplate.IApprovalTemplateStepOwner;
import org.colorcoding.ibas.approvalprocess.data.emApprovalStepOwnerType;
import org.colorcoding.ibas.approvalprocess.repository.BORepositoryApprovalProcess;
import org.colorcoding.ibas.bobas.MyConfiguration;
import org.colorcoding.ibas.bobas.approval.IApprovalData;
import org.colorcoding.ibas.bobas.bo.IBODocument;
import org.colorcoding.ibas.bobas.common.Criteria;
import org.colorcoding.ibas.bobas.common.Decimals;
import org.colorcoding.ibas.bobas.common.ICondition;
import org.colorcoding.ibas.bobas.common.ICriteria;
import org.colorcoding.ibas.bobas.common.IOperationMessage;
import org.colorcoding.ibas.bobas.common.IOperationResult;
import org.colorcoding.ibas.bobas.common.ISort;
import org.colorcoding.ibas.bobas.common.SortType;
import org.colorcoding.ibas.bobas.data.emApprovalResult;
import org.colorcoding.ibas.bobas.data.emApprovalStatus;
import org.colorcoding.ibas.bobas.data.emConditionOperation;
import org.colorcoding.ibas.bobas.data.emYesNo;
import org.colorcoding.ibas.bobas.organization.OrganizationFactory;
import org.colorcoding.ibas.businesspartner.bo.supplier.Supplier;
import org.colorcoding.ibas.businesspartner.repository.BORepositoryBusinessPartner;
import org.colorcoding.ibas.materials.bo.material.IMaterial;
import org.colorcoding.ibas.materials.bo.warehouse.IWarehouse;
import org.colorcoding.ibas.materials.repository.BORepositoryMaterials;
import org.colorcoding.ibas.purchase.bo.purchasecreditnote.IPurchaseCreditNote;
import org.colorcoding.ibas.purchase.bo.purchasecreditnote.IPurchaseCreditNoteItem;
import org.colorcoding.ibas.purchase.bo.purchasecreditnote.PurchaseCreditNote;
import org.colorcoding.ibas.purchase.bo.purchasedelivery.IPurchaseDelivery;
import org.colorcoding.ibas.purchase.bo.purchasedelivery.IPurchaseDeliveryItem;
import org.colorcoding.ibas.purchase.bo.purchasedelivery.PurchaseDelivery;
import org.colorcoding.ibas.purchase.bo.purchaseinvoice.IPurchaseInvoice;
import org.colorcoding.ibas.purchase.bo.purchaseinvoice.IPurchaseInvoiceItem;
import org.colorcoding.ibas.purchase.bo.purchaseinvoice.PurchaseInvoice;
import org.colorcoding.ibas.purchase.bo.purchaseorder.IPurchaseOrder;
import org.colorcoding.ibas.purchase.bo.purchaseorder.IPurchaseOrderItem;
import org.colorcoding.ibas.purchase.bo.purchaseorder.PurchaseOrder;
import org.colorcoding.ibas.purchase.repository.BORepositoryPurchase;

/**
 * 采购订单 → 采购交货 → 采购发票 → 采购贷项审批链测试。
 *
 * <p>覆盖：PU-D76 ~ PU-D79。各审批模板均开启可重复进入，验证直接修改和单据基于时的审批状态、请求数量及库存。</p>
 */
public class TestPurchaseApprovalChain extends AbstractPurchaseQuantityTestCase {

	/** PU-D76：完整采购链逐节点新建、修改和审批，来源单据保持已批准。 */
	public void testPU_D76_ReentrantApprovalAcrossPurchaseChain() throws Exception {
		runScenario(scenario -> {
			IPurchaseOrder order = scenario.order();
			scenario.assertInventory(0, 10);

			IPurchaseDelivery delivery = scenario.delivery(order.getPurchaseOrderItems().firstOrDefault());
			IPurchaseOrder sourceOrder = saved(scenario.purchase.fetchPurchaseOrder(order.getCriteria()));
			assertEqualsBD("Order closed quantity after delivery.", Decimals.valueOf(8),
					sourceOrder.getPurchaseOrderItems().firstOrDefault().getClosedQuantity());
			scenario.assertInventory(8, 2);

			IPurchaseInvoice invoice = scenario.invoice(delivery.getPurchaseDeliveryItems().firstOrDefault());
			scenario.assertInvoicedQuantity(delivery);
			scenario.assertInventory(8, 2);

			scenario.credit(invoice);
			scenario.assertCreditedQuantity(invoice);
			scenario.assertInventory(4, 2);
		});
	}

	/** PU-D77：基于已批准的交货开票，批准发票后交货保留原审批请求。 */
	public void testPU_D77_InvoiceFromApprovedDelivery() throws Exception {
		runScenario(scenario -> {
			IPurchaseDelivery delivery = scenario.delivery(null);
			scenario.invoice(delivery.getPurchaseDeliveryItems().firstOrDefault());
			scenario.assertInvoicedQuantity(delivery);
			scenario.assertInventory(8, 0);
		});
	}

	/** PU-D78：基于已批准的发票创建贷项，批准贷项后发票保留原审批请求。 */
	public void testPU_D78_CreditNoteFromApprovedInvoice() throws Exception {
		runScenario(scenario -> {
			// 独立收货补充库存，避免库存不足中断审批请求检查。
			scenario.delivery(null);
			IPurchaseInvoice invoice = scenario.invoice(null);
			scenario.credit(invoice);
			scenario.assertCreditedQuantity(invoice);
			scenario.assertInventory(10, 0);
		});
	}

	/** PU-D79：直接修改已批准的独立贷项，新建第二轮审批请求。 */
	public void testPU_D79_StandaloneCreditNoteReentersApprovalOnEdit() throws Exception {
		runScenario(scenario -> {
			scenario.invoice(null);
			scenario.credit(null);
			scenario.assertInventory(2, 0);
		});
	}

	private void runScenario(ScenarioTest test) throws Exception {
		String previousApprovalWay = MyConfiguration.getConfigValue(MyConfiguration.CONFIG_ITEM_APPROVAL_WAY, "");
		MyConfiguration.create().addConfigValue(MyConfiguration.CONFIG_ITEM_APPROVAL_WAY, "initial");
		try (BORepositoryMaterials materials = createMaterialsRepository();
				BORepositoryBusinessPartner partners = createBPRepository();
				BORepositoryPurchase purchase = createPurchaseRepository();
				BORepositoryApprovalProcess approvals = new BORepositoryApprovalProcess()) {
			approvals.setUserToken(OrganizationFactory.SYSTEM_USER);
			String tag = "PUAP-" + UUID.randomUUID().toString().substring(0, 8);
			Supplier supplier = new Supplier();
			supplier.setCode(tag);
			supplier.setName(tag);
			saved(partners.saveSupplier(supplier));
			IWarehouse warehouse = prepareWarehouse(materials);
			IMaterial material = prepareMaterial(materials, MaterialKind.INVENTORY, tag);

			Scenario scenario = new Scenario(purchase, approvals, materials, warehouse.getCode(), material, tag);
			try {
				for (String code : Arrays.asList(PurchaseOrder.BUSINESS_OBJECT_CODE, PurchaseDelivery.BUSINESS_OBJECT_CODE,
						PurchaseInvoice.BUSINESS_OBJECT_CODE, PurchaseCreditNote.BUSINESS_OBJECT_CODE)) {
					String objectCode = MyConfiguration.applyVariables(code);
					scenario.templates.put(objectCode, createTemplate(approvals, objectCode, tag));
				}
				test.run(scenario);
			} finally {
				for (IApprovalTemplate template : scenario.templates.values()) {
					template.setActivated(emYesNo.NO);
					saved(approvals.saveApprovalTemplate(template));
				}
			}
		} finally {
			MyConfiguration.create().addConfigValue(MyConfiguration.CONFIG_ITEM_APPROVAL_WAY, previousApprovalWay);
		}
	}

	@FunctionalInterface
	private interface ScenarioTest {
		void run(Scenario scenario) throws Exception;
	}

	private final class Scenario {
		private final BORepositoryPurchase purchase;
		private final BORepositoryApprovalProcess approvals;
		private final BORepositoryMaterials materials;
		private final String warehouse;
		private final IMaterial material;
		private final String supplier;
		private final Map<String, IApprovalTemplate> templates = new LinkedHashMap<>();
		private final List<Consumer<String>> approvedDocuments = new ArrayList<>();

		private Scenario(BORepositoryPurchase purchase, BORepositoryApprovalProcess approvals,
				BORepositoryMaterials materials, String warehouse, IMaterial material, String supplier) {
			this.purchase = purchase;
			this.approvals = approvals;
			this.materials = materials;
			this.warehouse = warehouse;
			this.material = material;
			this.supplier = supplier;
		}

		private IPurchaseOrder order() {
			IPurchaseOrder document = new PurchaseOrder();
			document.setSupplierCode(this.supplier);
			IPurchaseOrderItem line = document.getPurchaseOrderItems().create();
			line.setItemCode(this.material.getCode());
			line.setWarehouse(this.warehouse);
			line.setPrice(20);
			return this.exercise(document, this.purchase::savePurchaseOrder, this.purchase::fetchPurchaseOrder,
					(doc, quantity) -> doc.getPurchaseOrderItems().firstOrDefault().setQuantity(quantity), 12);
		}

		private IPurchaseDelivery delivery(IPurchaseOrderItem source) {
			IPurchaseDelivery document = new PurchaseDelivery();
			document.setSupplierCode(this.supplier);
			IPurchaseDeliveryItem line = document.getPurchaseDeliveryItems().create();
			line.setItemCode(this.material.getCode());
			line.setWarehouse(this.warehouse);
			line.setPrice(20);
			if (source != null) {
				line.setBaseDocumentType(source.getObjectCode());
				line.setBaseDocumentEntry(source.getDocEntry());
				line.setBaseDocumentLineId(source.getLineId());
			}
			return this.exercise(document, this.purchase::savePurchaseDelivery, this.purchase::fetchPurchaseDelivery,
					(doc, quantity) -> doc.getPurchaseDeliveryItems().firstOrDefault().setQuantity(quantity), 10);
		}

		private IPurchaseInvoice invoice(IPurchaseDeliveryItem source) {
			IPurchaseInvoice document = new PurchaseInvoice();
			document.setSupplierCode(this.supplier);
			IPurchaseInvoiceItem line = document.getPurchaseInvoiceItems().create();
			line.setItemCode(this.material.getCode());
			line.setWarehouse(this.warehouse);
			line.setPrice(20);
			if (source != null) {
				line.setBaseDocumentType(source.getObjectCode());
				line.setBaseDocumentEntry(source.getDocEntry());
				line.setBaseDocumentLineId(source.getLineId());
			}
			return this.exercise(document, this.purchase::savePurchaseInvoice, this.purchase::fetchPurchaseInvoice,
					(doc, quantity) -> doc.getPurchaseInvoiceItems().firstOrDefault().setQuantity(quantity), 8);
		}

		private void credit(IPurchaseInvoice source) {
			IPurchaseCreditNote document = new PurchaseCreditNote();
			document.setSupplierCode(this.supplier);
			IPurchaseCreditNoteItem line = document.getPurchaseCreditNoteItems().create();
			line.setItemCode(this.material.getCode());
			line.setWarehouse(this.warehouse);
			line.setPrice(20);
			if (source != null) {
				IPurchaseInvoiceItem sourceLine = source.getPurchaseInvoiceItems().firstOrDefault();
				line.setBaseDocumentType(sourceLine.getObjectCode());
				line.setBaseDocumentEntry(sourceLine.getDocEntry());
				line.setBaseDocumentLineId(sourceLine.getLineId());
			}
			this.exercise(document, this.purchase::savePurchaseCreditNote, this.purchase::fetchPurchaseCreditNote,
					(doc, quantity) -> doc.getPurchaseCreditNoteItems().firstOrDefault().setQuantity(quantity), 6);
		}

		private <T extends IBODocument> T exercise(T document, Function<T, IOperationResult<T>> save,
				Function<ICriteria, IOperationResult<T>> fetch, BiConsumer<T, Integer> setQuantity, int initialQuantity) {
			IApprovalTemplate template = this.templates.get(document.getObjectCode());
			return exerciseApproval(this.approvals, template, this.approvedDocuments, document, save, fetch,
					setQuantity, initialQuantity);
		}

		private void assertInvoicedQuantity(IPurchaseDelivery delivery) {
			IPurchaseDelivery source = saved(this.purchase.fetchPurchaseDelivery(delivery.getCriteria()));
			assertEqualsBD("Delivery closed quantity after invoicing.", Decimals.valueOf(6),
					source.getPurchaseDeliveryItems().firstOrDefault().getClosedQuantity());
		}

		private void assertCreditedQuantity(IPurchaseInvoice invoice) {
			IPurchaseInvoice source = saved(this.purchase.fetchPurchaseInvoice(invoice.getCriteria()));
			assertEqualsBD("Invoice closed quantity after credit note.", Decimals.valueOf(4),
					source.getPurchaseInvoiceItems().firstOrDefault().getClosedQuantity());
		}

		private void assertInventory(int onHand, int onOrdered) throws Exception {
			assertQuantities(this.materials, this.material, this.warehouse, Decimals.valueOf(onHand), Decimals.VALUE_ZERO,
					Decimals.valueOf(onOrdered));
		}
	}

	private IApprovalTemplate createTemplate(BORepositoryApprovalProcess approvals, String objectCode,
			String supplierCode) {
		ApprovalTemplate template = new ApprovalTemplate();
		template.setApprovalObjectCode(objectCode);
		template.setName(supplierCode);
		template.setActivated(emYesNo.YES);
		template.setReentrant(emYesNo.YES);
		IApprovalTemplateStep step = template.getApprovalTemplateSteps().create();
		step.setStepOrder(1);
		step.setStepName("采购审批");
		IApprovalTemplateStepCondition condition = step.getApprovalTemplateStepConditions().create();
		condition.setPropertyName("CardCode");
		condition.setOperation(emConditionOperation.EQUAL);
		condition.setConditionValue(supplierCode);
		IApprovalTemplateStepOwner owner = step.getApprovalTemplateStepOwners().create();
		owner.setStepOwnerType(emApprovalStepOwnerType.USER);
		owner.setStepOwner(OrganizationFactory.SYSTEM_USER.getId());
		return saved(approvals.saveApprovalTemplate(template));
	}

	private <T extends IBODocument> T exerciseApproval(BORepositoryApprovalProcess approvals, IApprovalTemplate template,
			List<Consumer<String>> approvedDocuments, T document, Function<T, IOperationResult<T>> save,
			Function<ICriteria, IOperationResult<T>> fetch, BiConsumer<T, Integer> setQuantity, int initialQuantity) {
		setQuantity.accept(document, initialQuantity);
		T created = saved(save.apply(document));
		ICriteria criteria = created.getCriteria();
		T current = saved(fetch.apply(criteria));
		IApprovalRequest first = assertRequests(approvals, template, current, emApprovalStatus.PROCESSING, 1,
				"After creation");
		approvedDocuments.forEach(check -> check.accept(document.getObjectCode() + " after creation"));

		setQuantity.accept(current, initialQuantity - 1);
		saved(save.apply(current));
		current = saved(fetch.apply(criteria));
		assertEquals("Editing a pending document must keep its first request.", first.getObjectKey(),
				assertRequests(approvals, template, current, emApprovalStatus.PROCESSING, 1, "After pending edit")
						.getObjectKey());
		approvedDocuments.forEach(check -> check.accept(document.getObjectCode() + " after pending edit"));

		approve(approvals, first);
		current = saved(fetch.apply(criteria));
		assertEquals(first.getObjectKey(),
				assertRequests(approvals, template, current, emApprovalStatus.APPROVED, 1, "After first approval")
						.getObjectKey());
		approvedDocuments.forEach(check -> check.accept(document.getObjectCode() + " after first approval"));

		setQuantity.accept(current, initialQuantity - 2);
		saved(save.apply(current));
		current = saved(fetch.apply(criteria));
		IApprovalRequest second = assertRequests(approvals, template, current, emApprovalStatus.PROCESSING, 2,
				"After approved document edit");
		assertTrue("Directly editing an approved document must start a new request.",
				second.getObjectKey() > first.getObjectKey());
		approvedDocuments.forEach(check -> check.accept(document.getObjectCode() + " after approved document edit"));

		approve(approvals, second);
		Consumer<String> checkApproved = stage -> {
			IBODocument reloaded = saved(fetch.apply(criteria));
			assertEquals("The source document must keep its second approved request.", second.getObjectKey(),
					assertRequests(approvals, template, reloaded, emApprovalStatus.APPROVED, 2, stage).getObjectKey());
		};
		checkApproved.accept(document.getObjectCode() + " after second approval");
		approvedDocuments.forEach(check -> check.accept(document.getObjectCode() + " after second approval"));
		approvedDocuments.add(checkApproved);
		return saved(fetch.apply(criteria));
	}

	private void approve(BORepositoryApprovalProcess approvals, IApprovalRequest request) {
		IOperationMessage result = approvals.approval(request.getObjectKey(), 1, emApprovalResult.APPROVED, "采购审批回归",
				OrganizationFactory.SYSTEM_USER.getToken());
		assertEquals(result.getMessage(), 0, result.getResultCode());
	}

	private IApprovalRequest assertRequests(BORepositoryApprovalProcess approvals, IApprovalTemplate template,
			IBODocument document, emApprovalStatus status, int count, String stage) {
		IApprovalData data = (IApprovalData) document;
		ICriteria criteria = new Criteria();
		ICondition condition = criteria.getConditions().create();
		condition.setAlias(ApprovalRequest.PROPERTY_BOKEYS);
		condition.setValue(data.getIdentifiers());
		ISort sort = criteria.getSorts().create();
		sort.setAlias(ApprovalRequest.PROPERTY_OBJECTKEY);
		sort.setSortType(SortType.DESCENDING);
		IOperationResult<IApprovalRequest> result = approvals.fetchApprovalRequest(criteria);
		assertEquals(result.getMessage(), 0, result.getResultCode());
		String context = stage + " " + data.getIdentifiers();
		assertEquals(context + " approval request count (document status " + data.getApprovalStatus() + ").",
				count, result.getResultObjects().size());
		assertEquals(context + " document approval status.", status, data.getApprovalStatus());
		for (int i = 0; i < count; i++) {
			IApprovalRequest request = result.getResultObjects().get(i);
			assertEquals(context + " approval template.", template.getObjectKey(), request.getApprovalTemplate());
			assertEquals(context + " request must allow reentry.", emYesNo.YES, request.getReentrant());
			assertEquals(context + " status of request " + request.getObjectKey() + ".",
					i == 0 ? status : emApprovalStatus.APPROVED, request.getApprovalStatus());
		}
		return result.getResultObjects().firstOrDefault();
	}

	private <T> T saved(IOperationResult<T> result) {
		assertEquals(result.getMessage(), 0, result.getResultCode());
		T document = result.getResultObjects().firstOrDefault();
		assertNotNull("Save or fetch must return an object.", document);
		return document;
	}
}
