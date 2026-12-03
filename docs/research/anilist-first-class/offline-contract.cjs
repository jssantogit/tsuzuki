"use strict";
// Research-only. No network, production registry or upstream fixture.
function normalizePage(response, requestedPage, seenIds = []) {
  const reject = reason => ({status:"REJECTED",reason,items:[],nextPage:null,terminal:false});
  if(!Number.isSafeInteger(requestedPage)||requestedPage<1) return reject("INVALID_REQUEST");
  if(!response||typeof response!=="object") return reject("INVALID_RESPONSE");
  if("errors" in response && (!Array.isArray(response.errors)||response.errors.length)) return reject("GRAPHQL_ERROR");
  const p=response.data?.Page;
  if(!p||!Array.isArray(p.media)||p.pageInfo?.currentPage!==requestedPage||typeof p.pageInfo.hasNextPage!=="boolean") return reject("INVALID_PAGE");
  if(p.pageInfo.hasNextPage && !p.media.length) return reject("EMPTY_NONTERMINAL");
  const seen=new Set(seenIds), malClaims=new Set(), items=[];
  const positive=n=>Number.isSafeInteger(n)&&n>0;
  const count=n=>n==null||(Number.isSafeInteger(n)&&n>=0);
  for(const m of p.media){
    if(!m||m.type!=="MANGA"||m.format!=null&&!["MANGA","NOVEL","ONE_SHOT"].includes(m.format)||!positive(m.id)||seen.has(m.id))return reject("INVALID_OR_DUPLICATE_MEDIA");
    if(m.idMal!=null&&(!positive(m.idMal)||malClaims.has(m.idMal))) return reject("INVALID_OR_CONFLICTING_MAL_CLAIM");
    if(!m.title||!["romaji","english","native"].some(k=>typeof m.title[k]==="string"&&m.title[k].trim()))return reject("MISSING_TITLE");
    if(!count(m.chapters)||!count(m.volumes))return reject("INVALID_COUNT");
    if(m.averageScore!=null&&(!Number.isInteger(m.averageScore)||m.averageScore<0||m.averageScore>100))return reject("INVALID_SCORE");
    if(m.tags!=null&&!Array.isArray(m.tags))return reject("INVALID_TAGS");
    const tags=[],tagIds=new Set();
    for(const t of m.tags??[]){
      if(!t||!positive(t.id)||tagIds.has(t.id)||typeof t.name!=="string"||!t.name.trim()||t.rank!=null&&(!Number.isInteger(t.rank)||t.rank<0||t.rank>100))return reject("INVALID_TAG");
      tagIds.add(t.id);tags.push({id:t.id,name:t.name,rank:t.rank??null,spoiler:t.isMediaSpoiler??null});
    }
    seen.add(m.id);if(m.idMal!=null)malClaims.add(m.idMal);
    items.push({provider:"anilist",id:m.id,malClaim:m.idMal??null,titles:{romaji:m.title.romaji??null,english:m.title.english??null,native:m.title.native??null},format:m.format,countryOfOrigin:m.countryOfOrigin??null,chapterCount:m.chapters??null,volumeCount:m.volumes??null,averageScore:m.averageScore??null,tags});
  }
  return {status:"ACCEPTED",items,nextPage:p.pageInfo.hasNextPage?requestedPage+1:null,terminal:!p.pageInfo.hasNextPage};
}
function test(normalize) {
 const media={id:1,idMal:7,type:"MANGA",format:"MANGA",title:{romaji:"Synthetic work"},chapters:22,tags:[{id:4,name:"Synthetic theme",rank:80}]};
 const page=(rows,hasNextPage=false,currentPage=1)=>({data:{Page:{pageInfo:{currentPage,hasNextPage},media:rows}}});
 const cases=[
 [page([media]),1,[],"ACCEPTED"],
 [page([],false),1,[],"ACCEPTED"],
 [page([media],true),1,[],"ACCEPTED"],
 [page([],true),1,[],"EMPTY_NONTERMINAL"],
 [page([media],false,2),1,[],"INVALID_PAGE"],
 [{...page([media]),errors:[{message:"synthetic"}]},1,[],"GRAPHQL_ERROR"],
 [{data:null},1,[],"INVALID_PAGE"],
 [page([media,media]),1,[],"INVALID_OR_DUPLICATE_MEDIA"],
 [page([media]),1,[1],"INVALID_OR_DUPLICATE_MEDIA"],
 [page([{...media,type:"ANIME"}]),1,[],"INVALID_OR_DUPLICATE_MEDIA"],
 [page([{...media,format:"NOVEL"}]),1,[],"ACCEPTED"],
 [page([{...media,format:null}]),1,[],"ACCEPTED"],
 [page([{...media,format:"TV"}]),1,[],"INVALID_OR_DUPLICATE_MEDIA"],
 [page([media,{...media,id:2}]),1,[],"INVALID_OR_CONFLICTING_MAL_CLAIM"],
 [page([{...media,idMal:null},{...media,id:2,idMal:null}]),1,[],"ACCEPTED"],
 [page([{...media,title:{}}]),1,[],"MISSING_TITLE"],
 [page([{...media,chapters:-1}]),1,[],"INVALID_COUNT"],
 [page([{...media,averageScore:101}]),1,[],"INVALID_SCORE"],
 [page([{...media,tags:[{id:4,name:"tag",rank:-1}]}]),1,[],"INVALID_TAG"],
 [page([{...media,tags:[media.tags[0],media.tags[0]]}]),1,[],"INVALID_TAG"],
 ];
 for(const [r,p,s,want] of cases){const got=normalize(r,p,s);if((got.reason??got.status)!==want)throw Error(want+" != "+JSON.stringify(got));if(got.status==="REJECTED"&&(got.terminal||got.items.length))throw Error("unsafe rejection");}
 const result=normalize(page([media],true),1);
 const novel=normalize(page([{...media,id:2,format:"NOVEL"}]),1);
 const unknownFormat=normalize(page([{...media,id:3,format:null}]),1);
 if(result.items[0].chapterCount!==22||"chapters" in result.items[0]||result.items[0].averageScore!==null||result.nextPage!==2||result.items[0].tags[0].rank!==80)throw Error("metadata semantics");
 if(novel.items[0].format!=="NOVEL"||unknownFormat.items[0].format!==null)throw Error("native format semantics");
 return cases.length+1;
}
console.log("Synthetic assertions passed: "+test(normalizePage));
