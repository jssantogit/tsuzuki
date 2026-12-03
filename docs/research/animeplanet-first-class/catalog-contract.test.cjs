"use strict";
const {validateCatalogPage}=require("./catalog-contract.cjs");
function runTests(validate) {
  const scope = {provider:"animeplanet",scope:"search:fixture",cursor:null};
  const item = {sourceLocator:"synthetic:1",title:"Example"};
  const page = {provider:"animeplanet",scope:scope.scope,requestCursor:null,status:"COMPLETE_PAGE",items:[item],terminal:true,nextCursor:null};
  const cases = [
    ["valid terminal",page,scope,undefined,"ACCEPTED"],
    ["empty terminal",{...page,items:[]},scope,undefined,"ACCEPTED"],
    ["valid continuation",{...page,terminal:false,nextCursor:"p2"},scope,undefined,"ACCEPTED"],
    ["refusal",{...page,status:"ACCESS_REFUSED"},scope,undefined,"ACCESS_REFUSED"],
    ["rate limit",{...page,status:"RATE_LIMITED"},scope,undefined,"RATE_LIMITED"],
    ["partial",{...page,status:"PARTIAL"},scope,undefined,"PARTIAL"],
    ["upstream error",{...page,status:"SOURCE_ERROR"},scope,undefined,"SOURCE_ERROR"],
    ["foreign provider",{...page,provider:"mal"},scope,undefined,"SCOPE_MISMATCH"],
    ["foreign operation",{...page,scope:"details:fixture"},scope,undefined,"SCOPE_MISMATCH"],
    ["foreign cursor",{...page,requestCursor:"p3"},scope,undefined,"SCOPE_MISMATCH"],
    ["contradictory terminal",{...page,nextCursor:"p2"},scope,undefined,"CURSOR_CONTRADICTION"],
    ["cursor loop",{...page,terminal:false,nextCursor:"p2"},scope,{cursors:["p2"],locators:[]},"CURSOR_LOOP_OR_INVALID"],
    ["empty nonterminal",{...page,terminal:false,nextCursor:"p2",items:[]},scope,undefined,"EMPTY_NONTERMINAL"],
    ["duplicate within page",{...page,items:[item,item]},scope,undefined,"DUPLICATE_LOCATOR"],
    ["duplicate across pages",page,scope,{cursors:[],locators:[item.sourceLocator]},"DUPLICATE_LOCATOR"],
    ["same title different locators",{...page,items:[item,{...item,sourceLocator:"synthetic:2"}]},scope,undefined,"ACCEPTED"],
    ["invalid count",{...page,items:[{...item,chapterCount:-1}]},scope,undefined,"INVALID_COUNT"],
    ["invented canonical ID",{...page,items:[{...item,canonicalId:"mal:1"}]},scope,undefined,"UNRECOGNIZED_FIELD"],
    ["invented chapters",{...page,items:[{...item,chapters:[1,2]}]},scope,undefined,"UNRECOGNIZED_FIELD"],
    ["invalid alias",{...page,items:[{...item,aliases:[""]}]},scope,undefined,"INVALID_ALIASES"],
    ["invalid format",{...page,items:[{...item,format:"UNKNOWN_FORMAT"}]},scope,undefined,"INVALID_FORMAT"],
  ];
  const failures=[];
  for (const [name,p,s,prior,expected] of cases) {
    const r=validate(p,s,prior);
    if ((r.reason ?? r.status)!==expected || (r.status==="REJECTED" && (r.terminal||r.items.length))) failures.push(name);
  }
  const result=validate(page,scope);
  if(result.items[0].chapterCount!==null||result.items[0].format!=="UNKNOWN") failures.push("missing data stays unknown");
  const count=validate({...page,items:[{...item,chapterCount:20}]},scope);
  if(count.items[0].chapterCount!==20||"chapters" in count.items[0]) failures.push("counts are not chapter inventory");
  if(failures.length) throw new Error(failures.join(", "));
  return {passed:cases.length+2,failed:0};
}
console.log(JSON.stringify(runTests(validateCatalogPage)));
