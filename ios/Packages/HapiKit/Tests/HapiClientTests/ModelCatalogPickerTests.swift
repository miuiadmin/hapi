import Foundation
import HapiClient
import HapiProtocol
import Testing

/// The hub's model catalog on the native pickers (Android and iOS were left
/// behind by the web): a `<flavor>-models` row now says which gateway the
/// model lives on and whether this machine can use it; Claude's rows come
/// from `GET /api/machines/:id/claude-models`; a refused switch is said in
/// words instead of `HTTP 409 (model_unavailable)`.
///
/// Web reference: `web/src/components/AssistantChat/modelOptions.ts`
/// (`buildDshCatalogPickerOptions`, `buildClaudeCatalogPickerOptions`,
/// `getClaudeLaunchModelOptions`) and `web/src/lib/modelCatalogLabels.ts`.
/// Every gateway, machine and model name here is made up.
@Suite("Model catalog rows on pickers")
struct ModelCatalogPickerTests {
    // MARK: Fixtures (made-up names)

    /// dsh model ids are JSON `[route, model]` tuples, sent back verbatim.
    private static let aFirst = #"[\"hapi-aaaaaaaa\",\"a-first\"]"#
    private static let aShared = #"[\"hapi-aaaaaaaa\",\"shared\"]"#
    private static let bShared = #"[\"hapi-bbbbbbbb\",\"shared\"]"#
    private static let bSecond = #"[\"hapi-bbbbbbbb\",\"b-second\"]"#

    /// What `GET /api/sessions/:id/dsh-models` answers once the hub's model
    /// catalog is active: the machine's own gateway first, then a gateway
    /// whose key is on another machine that is away / too old.
    private func dshCatalog(revision: Int? = 7) -> AgentModelsResponse {
        AgentModelsResponse(
            success: true,
            availableModels: [
                AgentModelSummary(modelId: Self.aFirst, name: "A First", sourceId: "src_aaaaaaaa",
                                  sourceName: "Gateway A", available: true, isCurrent: true),
                AgentModelSummary(modelId: Self.aShared, name: "Shared", sourceId: "src_aaaaaaaa",
                                  sourceName: "Gateway A", available: true),
                AgentModelSummary(modelId: Self.bShared, name: "Shared", sourceId: "src_bbbbbbbb",
                                  sourceName: "Gateway B", available: false, unavailableReason: "machine-offline"),
                AgentModelSummary(modelId: Self.bSecond, name: "B Second", sourceId: "src_bbbbbbbb",
                                  sourceName: "Gateway B", available: false, unavailableReason: "machine-old-runner"),
            ],
            catalogRevision: revision
        )
    }

    private func session(
        flavor: String,
        model: String? = nil,
        effort: String? = nil,
        modelReasoningEffort: String? = nil,
        active: Bool = true,
        modelSourceId: String? = nil
    ) -> Session {
        Session(
            id: "s1", namespace: "default", seq: 1, createdAt: 1, updatedAt: 1,
            active: active, activeAt: 1,
            metadata: SessionMetadata(path: "/repo", host: "box", flavor: flavor, modelSourceId: modelSourceId),
            metadataVersion: 1, agentState: nil, agentStateVersion: 1, thinking: false, thinkingAt: 0,
            model: model, modelReasoningEffort: modelReasoningEffort, effort: effort
        )
    }

    // MARK: clients-2 · dsh rows carry the gateway and the reachability

    @Test func agentRowsDecodeTheCatalogFieldsAndStayDecodableWithoutThem() throws {
        let catalog = try HapiJSON.decoder.decode(
            AgentModelsResponse.self,
            from: Data(#"""
            {"success":true,"catalogRevision":7,"currentModelId":"[\"hapi-aaaaaaaa\",\"a-first\"]",
             "availableModels":[
              {"modelId":"[\"hapi-aaaaaaaa\",\"a-first\"]","name":"A First",
               "sourceId":"src_aaaaaaaa","sourceName":"Gateway A","available":true,"isCurrent":true},
              {"modelId":"[\"hapi-bbbbbbbb\",\"b-second\"]","name":"B Second",
               "sourceId":"src_bbbbbbbb","sourceName":"Gateway B","available":false,"unavailableReason":"machine-offline"}
            ]}
            """#.utf8)
        )
        #expect(catalog.catalogRevision == 7)
        let current = try #require(catalog.availableModels?.first)
        #expect(current.sourceId == "src_aaaaaaaa")
        #expect(current.sourceName == "Gateway A")
        #expect(current.available == true)
        #expect(current.isCurrent == true)
        let away = try #require(catalog.availableModels?.last)
        #expect(away.sourceId == "src_bbbbbbbb")
        #expect(away.available == false)
        #expect(away.unavailableReason == "machine-offline")
        #expect(away.isCurrent == nil)

        // An older hub (or the runner's own list) sends none of it.
        let plain = try HapiJSON.decoder.decode(
            AgentModelsResponse.self,
            from: Data(#"{"success":true,"availableModels":[{"modelId":"m","name":"M"}]}"#.utf8)
        )
        #expect(plain.catalogRevision == nil)
        let row = try #require(plain.availableModels?.first)
        #expect(row.sourceId == nil && row.sourceName == nil && row.available == nil)
        #expect(row.unavailableReason == nil && row.isCurrent == nil)
    }

    @Test func dshSessionRowsGroupByGatewayAndGreyOutWhatThisMachineCannotUse() {
        let options = AgentModelCatalog.sessionModelOptions(
            flavor: .dsh, response: dshCatalog(), currentModel: Self.aFirst
        )
        // The hub's order stands (own gateway first); each row names its
        // gateway, so the two "Shared" rows are told apart; a row this
        // machine cannot use is still listed, disabled, with the reason.
        #expect(options == [
            CatalogOption(value: nil, label: "Default"),
            CatalogOption(value: Self.aFirst, label: "A First", group: "Gateway A"),
            CatalogOption(value: Self.aShared, label: "Shared", group: "Gateway A"),
            CatalogOption(value: Self.bShared, label: "Shared", group: "Gateway B",
                          disabled: true, disabledReason: "That machine is offline"),
            CatalogOption(value: Self.bSecond, label: "B Second", group: "Gateway B",
                          disabled: true, disabledReason: "That machine's hapi needs an update"),
        ])
    }

    @Test func dshNewSessionRowsFollowTheCatalogToo() {
        let options = AgentModelCatalog.newSessionModelOptions(flavor: .dsh, response: dshCatalog())
        #expect(options == [
            NewSessionOption(value: "auto", label: "Default"),
            NewSessionOption(value: Self.aFirst, label: "A First", group: "Gateway A"),
            NewSessionOption(value: Self.aShared, label: "Shared", group: "Gateway A"),
            NewSessionOption(value: Self.bShared, label: "Shared", group: "Gateway B",
                             disabled: true, disabledReason: "That machine is offline"),
            NewSessionOption(value: Self.bSecond, label: "B Second", group: "Gateway B",
                             disabled: true, disabledReason: "That machine's hapi needs an update"),
        ])
    }

    @Test func dshRowsStayFlatWhileTheCatalogIsNotAnswering() {
        // No `catalogRevision` (older hub, or the runner's own list): exactly
        // the rows as before, whatever the row fields say.
        let session = AgentModelCatalog.sessionModelOptions(
            flavor: .dsh, response: dshCatalog(revision: nil), currentModel: nil
        )
        #expect(session == [
            CatalogOption(value: nil, label: "Default"),
            CatalogOption(value: Self.aFirst, label: "A First"),
            CatalogOption(value: Self.aShared, label: "Shared"),
            CatalogOption(value: Self.bShared, label: "Shared"),
            CatalogOption(value: Self.bSecond, label: "B Second"),
        ])
        let form = AgentModelCatalog.newSessionModelOptions(flavor: .dsh, response: dshCatalog(revision: nil))
        #expect(form == [
            NewSessionOption(value: "auto", label: "Default"),
            NewSessionOption(value: Self.aFirst, label: "A First"),
            NewSessionOption(value: Self.aShared, label: "Shared"),
            NewSessionOption(value: Self.bShared, label: "Shared"),
            NewSessionOption(value: Self.bSecond, label: "B Second"),
        ])
    }

    @Test func sessionConfigSheetGetsTheAnnotatedDshRows() {
        let sheet = buildSessionConfigState(
            detail: session(flavor: "dsh", model: Self.aFirst), summary: nil,
            codexModels: .idle, agentModels: .loaded(dshCatalog())
        )
        #expect(sheet.model == Self.aFirst)
        #expect(sheet.modelOptions?.last == CatalogOption(
            value: Self.bSecond, label: "B Second", group: "Gateway B",
            disabled: true, disabledReason: "That machine's hapi needs an update"
        ))
        #expect(sheet.modelOptions?.filter(\.disabled).map(\.value) == [Self.bShared, Self.bSecond])
    }

    @Test func anUnlistedCurrentDshModelStaysVisibleAlongsideTheCatalog() {
        // A session still on a model the list no longer offers keeps its row
        // (right after Default) — the list never blanks the current model.
        let options = AgentModelCatalog.sessionModelOptions(
            flavor: .dsh, response: dshCatalog(), currentModel: #"[\"hapi-cccccccc\",\"c-old\"]"#
        )
        #expect(options.prefix(2) == [
            CatalogOption(value: nil, label: "Default"),
            CatalogOption(value: #"[\"hapi-cccccccc\",\"c-old\"]"#, label: #"[\"hapi-cccccccc\",\"c-old\"]"#),
        ])
        #expect(options.count == 6)
    }

    @Test func pickerRowsBucketByGatewayInFirstAppearanceOrder() {
        // The rows without a gateway lead as one unnamed bucket; each
        // gateway follows in the order it first appears, rows in order.
        let groups = ModelCatalog.grouped(AgentModelCatalog.sessionModelOptions(
            flavor: .dsh, response: dshCatalog(), currentModel: nil
        ))
        #expect(groups == [
            OptionGroup(name: nil, options: [CatalogOption(value: nil, label: "Default")]),
            OptionGroup(name: "Gateway A", options: [
                CatalogOption(value: Self.aFirst, label: "A First", group: "Gateway A"),
                CatalogOption(value: Self.aShared, label: "Shared", group: "Gateway A"),
            ]),
            OptionGroup(name: "Gateway B", options: [
                CatalogOption(value: Self.bShared, label: "Shared", group: "Gateway B",
                              disabled: true, disabledReason: "That machine is offline"),
                CatalogOption(value: Self.bSecond, label: "B Second", group: "Gateway B",
                              disabled: true, disabledReason: "That machine's hapi needs an update"),
            ]),
        ])
        // A bare list (no catalog) is one unnamed bucket.
        #expect(ModelCatalog.grouped(NewSessionCatalogs.claudeModels) == [
            OptionGroup(name: nil, options: NewSessionCatalogs.claudeModels),
        ])
    }

    @Test func unknownReasonCodesFallBackToThePlainSentence() {
        // The reason codes the hub puts on rows and refusals; an unknown
        // one (a newer hub) still gets words rather than a raw code.
        #expect(ModelCatalogText.unavailableReason("http-401") == "Wrong key")
        #expect(ModelCatalogText.unavailableReason("http-403") == "Wrong key")
        #expect(ModelCatalogText.unavailableReason("network") == "This machine can't connect")
        #expect(ModelCatalogText.unavailableReason("timeout") == "This machine can't connect")
        #expect(ModelCatalogText.unavailableReason("machine-offline") == "That machine is offline")
        #expect(ModelCatalogText.unavailableReason("machine-old-runner") == "That machine's hapi needs an update")
        #expect(ModelCatalogText.unavailableReason("no-key") == "This machine can't use it")
        #expect(ModelCatalogText.unavailableReason("not-mounted") == "This machine can't use it")
        #expect(ModelCatalogText.unavailableReason("made-up-code") == "This machine can't use it")
        #expect(ModelCatalogText.unavailableReason(nil) == "This machine can't use it")
    }
}
