import assert from "node:assert/strict";
import fs from "node:fs";
import path from "node:path";
import test from "node:test";

const serverSrc = fs.readFileSync(path.resolve("server.ts"), "utf8");

test("provider update route preserves PATCH and exposes authenticated POST alias after static routes", () => {
  const policyIdx = serverSrc.indexOf('app.post("/api/providers/policy"');
  const reorderIdx = serverSrc.indexOf('app.post("/api/providers/reorder"');
  const patchIdx = serverSrc.indexOf(
    'app.patch("/api/providers/:id", requireProviderAdmin, handleUpdateProvider);'
  );
  const postIdx = serverSrc.indexOf(
    'app.post("/api/providers/:id", requireProviderAdmin, handleUpdateProvider);'
  );

  assert.ok(policyIdx >= 0, "policy route must exist");
  assert.ok(reorderIdx >= 0, "reorder route must exist");
  assert.ok(patchIdx > policyIdx && patchIdx > reorderIdx, "PATCH /:id must follow static routes");
  assert.ok(postIdx > policyIdx && postIdx > reorderIdx, "POST /:id alias must follow static routes");
});

test("provider key update route preserves PATCH and exposes authenticated POST alias sharing handler", () => {
  assert.ok(
    serverSrc.includes(
      'app.patch("/api/providers/:id/keys/:keyId", requireProviderAdmin, handleUpdateProviderKey);'
    ),
    "PATCH /:id/keys/:keyId must be preserved for web compatibility"
  );
  assert.ok(
    serverSrc.includes(
      'app.post("/api/providers/:id/keys/:keyId", requireProviderAdmin, handleUpdateProviderKey);'
    ),
    "POST /:id/keys/:keyId alias must share handleUpdateProviderKey with requireProviderAdmin"
  );
});

test("no single-segment static POST /api/providers/* route is shadowed by POST /api/providers/:id", () => {
  const postAliasIdx = serverSrc.indexOf(
    'app.post("/api/providers/:id", requireProviderAdmin, handleUpdateProvider);'
  );
  assert.ok(postAliasIdx >= 0);
  const afterAlias = serverSrc.slice(postAliasIdx);
  const singleSegmentStaticPost = /app\.post\("\/api\/providers\/(?!:)[^"/]+"/g;
  const shadowed = afterAlias.match(singleSegmentStaticPost) ?? [];
  assert.deepEqual(shadowed, []);
});
