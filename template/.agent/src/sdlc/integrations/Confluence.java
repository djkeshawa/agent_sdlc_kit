package sdlc.integrations;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import sdlc.core.Config;
import sdlc.core.Ctx;
import sdlc.core.Store;
import sdlc.core.UsageException;
import sdlc.util.Http;
import sdlc.util.Json;
import sdlc.workflow.Wiki;

public final class Confluence implements Wiki {
    private final Config cfg;
    private final Jira.Transport transport;

    public Confluence(Config cfg) {
        this(cfg, null);
    }

    public Confluence(Config cfg, Jira.Transport transport) {
        this.cfg = cfg;
        this.transport = transport;
    }

    private String auth() {
        String token = Ctx.secret("CONFLUENCE_TOKEN", Ctx.secret("JIRA_TOKEN", ""));
        if (token.isBlank()) throw new UsageException("CONFLUENCE_TOKEN (or JIRA_TOKEN on Cloud) is not set in .agent/local.env");
        if (cfg.cloud()) return Http.basic(Ctx.secret("CONFLUENCE_USER", Ctx.need("JIRA_USER", "your Atlassian e-mail")), token);
        return "Bearer " + token;
    }

    private Object call(String method, String path, Object body) {
        return transport != null ? transport.call(method, path, body) : Http.json(method, cfg.serviceUrl("confluence") + path, auth(), body);
    }

    @Override
    public Page page(String id) {
        if (cfg.cloud()) {
            Object p = call("GET", "/api/v2/pages/" + Http.enc(id) + "?body-format=storage", null);
            String spaceId = Json.str(p, "spaceId");
            String spaceKey = spaceId.isBlank() ? "" : Json.str(call("GET", "/api/v2/spaces/" + Http.enc(spaceId), null), "key");
            return new Page(id, Json.str(p, "title"), spaceKey, version(p), Json.str(p, "body.storage.value"), cfg.serviceUrl("confluence") + Json.str(p, "_links.webui"), Json.str(p, "version.authorId"));
        }
        Object p = call("GET", "/rest/api/content/" + Http.enc(id) + "?expand=body.storage,version,space", null);
        String by = Json.str(p, "version.by.username").isBlank() ? Json.str(p, "version.by.accountId") : Json.str(p, "version.by.username");
        return new Page(id, Json.str(p, "title"), Json.str(p, "space.key"), version(p), Json.str(p, "body.storage.value"), cfg.serviceUrl("confluence") + Json.str(p, "_links.webui"), by);
    }

    @Override
    public List<Ref> titled(String words, List<String> spaces) {
        String in = spaces.isEmpty() ? "" : " AND space in (" + String.join(",", spaces.stream().map(x -> "\"" + x + "\"").toList()) + ")";
        return search("type = page AND title ~ \"\\\"" + words + "\\\"\"" + in, 50);
    }

    @Override
    public void ping() {
        search("type = space", 1);
    }

    private List<Object> results(String path) {
        return Json.list(Json.at(call("GET", path, null), "results"));
    }

    private Ref ref(Object page, String spaceKey) {
        return new Ref(Json.str(page, "id"), Json.str(page, "title"), spaceKey, Json.str(page, "version.number"), cfg.serviceUrl("confluence") + Json.str(page, "_links.webui"));
    }

    private List<Ref> search(String cql, int limit) {
        boolean cloud = cfg.cloud();
        String path = cloud ? "/rest/api/search" : "/rest/api/content/search";
        String query = Http.query(Map.of("cql", cql, "limit", String.valueOf(limit), "expand", cloud ? "content.space,content.version" : "space,version"));
        List<Ref> out = new ArrayList<>();
        for (Object item : results(path + query)) {
            Object page = cloud ? Json.at(item, "content") : item;
            if (!cloud || page != null) out.add(ref(page, Json.str(page, "space.key")));
        }
        return out;
    }

    // Cloud addresses a space by id, Data Center by key. A missing Cloud space differs from a missing page.
    private record Lookup(String space, List<Object> pages) {}

    private Lookup lookup(String key, String title) {
        if (!cfg.cloud()) return new Lookup(key, results("/rest/api/content?spaceKey=" + Http.enc(key) + "&title=" + Http.enc(title) + "&expand=version"));
        List<Object> spaces = spaces(key);
        if (spaces.isEmpty()) return null;
        String id = Json.str(spaces.get(0), "id");
        return new Lookup(id, results("/api/v2/pages?space-id=" + Http.enc(id) + "&title=" + Http.enc(title)));
    }

    private List<Object> spaces(String key) {
        return results((cfg.cloud() ? "/api/v2/spaces?keys=" : "/rest/api/space?spaceKey=") + Http.enc(key));
    }

    @Override
    public boolean visible(String space) {
        return !spaces(space).isEmpty();
    }

    @Override
    public Ref byTitle(String spaceKey, String title) {
        Lookup found = lookup(spaceKey, title);
        return found == null || found.pages().isEmpty() ? null : ref(found.pages().get(0), spaceKey);
    }

    @Override
    public Page publish(String spaceKey, String parentId, String title, String storage) {
        Lookup found = lookup(spaceKey, title);
        if (found == null) throw new UsageException("Confluence space " + spaceKey + " not found or not visible to this account.");
        boolean cloud = cfg.cloud(), create = found.pages().isEmpty();
        String path = cloud ? "/api/v2/pages" : "/rest/api/content";
        String id = create ? "" : Json.str(found.pages().get(0), "id");
        Map<String, Object> page;
        if (cloud) {
            page = Store.map(create ? "spaceId" : "id", create ? found.space() : id, "status", "current", "title", title,
                    "body", Store.map("representation", "storage", "value", storage));
            if (create && !parentId.isBlank()) page.put("parentId", parentId);
        } else {
            page = Store.map("type", "page", "title", title, "space", Store.map("key", spaceKey),
                    "body", Store.map("storage", Store.map("value", storage, "representation", "storage")));
            if (create && !parentId.isBlank()) page.put("ancestors", List.of(Store.map("id", parentId)));
        }
        if (!create) {
            Map<String, Object> version = Store.map("number", version(found.pages().get(0)) + 1);
            if (cloud) version.put("message", "updated by sdlc from git");
            page.put("version", version);
        }
        Object r = create ? call("POST", path, page) : call("PUT", path + "/" + id, page);
        Page result = new Page(Json.str(r, "id"), title, spaceKey, version(r), storage, cfg.serviceUrl("confluence") + Json.str(r, "_links.webui"), "");
        Store.log("atlassian", Store.map("action", "confluence-publish", "title", title, "id", result.id(), "version", result.version()));
        return result;
    }

    private static int version(Object page) {
        return (int) Double.parseDouble(Json.str(page, "version.number"));
    }

    @Override
    public void attach(String pageId, String fileName, byte[] data, String mime) {
        String path = "/rest/api/content/" + Http.enc(pageId) + "/child/attachment";
        boolean cloud = cfg.cloud();
        if (!cloud) {
            List<Object> existing = results(path + "?filename=" + Http.enc(fileName));
            if (!existing.isEmpty()) path += "/" + Json.str(existing.get(0), "id") + "/data";
        }
        Http.upload(cloud ? "PUT" : "POST", cfg.serviceUrl("confluence") + path, auth(), fileName, data, mime);
        Store.log("atlassian", Store.map("action", "confluence-attach", "page", pageId, "file", fileName));
    }

    @Override
    public String compare(Page page, int from) {
        return cfg.serviceUrl("confluence") + "/pages/diffpagesbyversion.action?pageId=" + page.id() + "&selectedPageVersions=" + from + "&selectedPageVersions=" + page.version();
    }
}
