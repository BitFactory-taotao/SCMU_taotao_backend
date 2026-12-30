// Node 22+，从仓库根目录执行 node src/test/acceptance/frontend.cjs。
// 仅用于一次性 test 库。应用监听 127.0.0.1:35935，开启演示登录、上传幂等，
// S3 使用 http://127.0.0.1:35936 和路径式寻址。预置分类、推荐参数、管理员 qaadmin。
// 设置 QA_ADMIN_PASSWORD 和 QA_DISPOSABLE=yes。保留本轮业务数据供交叉核对，结束后销毁隔离实例。
const fs = require('node:fs')
const http = require('node:http')
const { randomUUID } = require('node:crypto')
const { setTimeout: pause } = require('node:timers/promises')
const base = 'http://127.0.0.1:35935/api/v1/campus-taotao'
if (process.env.QA_DISPOSABLE !== 'yes' || !process.env.QA_ADMIN_PASSWORD) throw Error('需要隔离实例和临时管理员')
const prefix = 'qa' + randomUUID().slice(0,8)
const docs = ['二手市场接口文档.md','Web 管理系统RESTful 接口文档.md'].map(f=>fs.readFileSync('docs/'+f,'utf8'))
const routes = docs.flatMap(doc=>doc.split(/\r?\n/).filter(line=>line.startsWith('| ' + String.fromCharCode(96)))
    .map(line=>line.split(String.fromCharCode(96))[1]).filter(x=>/^(GET|POST|PUT|DELETE) \//.test(x)))
const patterns = new Map([...new Set(routes)].map(route=>[route,new RegExp('^'+route.replace(/\{\w+\}/g,'[^/]+')+'$')]))
const hits = new Set(), failures = new Set()
let requests = 0, checks = 0, failedChecks = 0
function expect(ok,label) {
    checks++
    if(!ok) failedChecks++
    if(!ok && !failures.has(label)) {
        failures.add(label)
        console.log('FAIL',label)
    }
}
async function scenario(label,fn) {
    const before = failedChecks
    try { await fn() }
    catch(e) { expect(false,label+' 中断 '+ e.name+' '+e.stack.split('\n')[1].trim()) }
    console.log(failedChecks===before?'PASS':'CHECK',label)
}
function shape(obj,spec,label) {
    for(const entry of spec.split(' ')) {
        const [key,t='string'] = entry.split(':')
        const v=obj?.[key]
        expect(t==='array'?Array.isArray(v):t==='int'?Number.isSafeInteger(v):v!=null && typeof v===t,label+' '+key+' 必须为 '+t)
    }
}
function page(data,label) {
    shape(data,'pages:int total:int list:array',label)
    return data?.list||[]
}
const idIn = (rows,id)=>rows.some(x=>x.id===id)
// 直接从两份文档读取字段表。仅要求“总是”字段存在，可选字段返回时检查类型。
const schemas=new Map()
for(const doc of docs) {
    for(const block of doc.split(/^### /m)) {
        const [name,...lines]=block.split(/\r?\n/)
        const fields=[]
        for(const line of lines) {
            const columns=line.split('|').map(s=>s.replaceAll(String.fromCharCode(96),'').trim())
            const [,key,type,condition]=columns
            if(!/^[a-zA-Z_]\w*$/.test(key)||!['总是','有值时','条件返回'].includes(condition)) continue
            fields.push({key,type,required:condition==='总是'})
        }
        if(fields.length) schemas.set(name,fields)
    }
}
function verifyObject(obj,schema,label) {
    const fields=schemas.get(schema)
    expect(!!fields,'未找到字段表 '+schema)
    for(const {key,type,required} of fields||[]) {
        const val=obj?.[key]
        if(!required && val==null) continue
        const nested=type.match(/^\[(.+?)\]/)?.[1]
        const kind=/数组|\[\]$/.test(type)?'array':nested?'object':/^int/.test(type)?'int':type
        if(['array','object','int','number','boolean','string'].includes(kind)) shape(obj,key+':'+kind,label+' '+schema)
        if(nested && val!=null && schemas.has(nested)) {
            for(const child of Array.isArray(val)?val:[val]) verifyObject(child,nested,label)
        }
    }
}
const responseModels={
    'POST /login':'学生登录结果','GET /userInfo':'兼容接口用户资料','GET /user/info':'个人资料数据',
    'GET /user/{userId}/home':'他人主页数据','GET /goods/{goodsId}':'商品详情数据',
    'GET /goods/{goodsId}/trade':'联系卖家结果','POST /messages/goods/{goodsId}/contact':'联系卖家结果',
    'POST /messages/{chatId}':'消息发送结果','POST /messages/{chatId}/media':'消息发送结果',
    'GET /goods/preference/categories':'偏好分类调试数据','GET /goods/statistics':'推荐监控数据',
    'POST /admin/login':'管理员登录结果','GET /admin/auth/profile':'管理员资料',
    'GET /admin/statistics/overview':'工作台统计数据','GET /admin/goods/audit/{goodsId}':'商品详情数据',
    'GET /admin/feedback/{feedbackId}':'管理端反馈列表项','GET /admin/reports/{reportId}':'举报详情',
    'PUT /admin/reports/{reportId}/verify':'举报审核结果','GET /admin/users/risk/{userId}/metrics':'风险账号详情',
    'GET /admin/solved-items/detail':'已处理事项详情'
}
const rowModels={
    'GET /goods':'商品摘要','GET /goods/search':'商品摘要','GET /user/goods/sell':'商品摘要',
    'GET /user/goods/buy':'商品摘要','GET /user/favorites':'商品摘要','GET /user/goods/bought':'已购商品列表项',
    'GET /messages':'会话摘要','GET /messages/{chatId}':'HTTP 历史消息','GET /feedback':'学生反馈列表项',
    'GET /admin/feedback/list':'管理端反馈列表项','GET /admin/reports':'举报列表项',
    'GET /admin/users/risk/list':'风险账号列表项','GET /admin/goods/audit/list':'商品摘要',
    'GET /admin/solved-items/list':'已处理反馈列表项'
}
function checkResponse(route,data) {
    if(responseModels[route]) verifyObject(data,responseModels[route],route)
    if(rowModels[route]) {
        const rows=Array.isArray(data)?data:page(data,route)
        for(const row of rows) verifyObject(row,rowModels[route],route)
    }
}
async function authMatrix() {
    const open=['POST /login','POST /admin/login','GET /goods/categories','GET /goods','GET /goods/search',
        'GET /goods/{goodsId}','GET /user/{userId}/home','POST /test-only/auth/token']
    for(const route of patterns.keys()) {
        if(open.includes(route)) continue
        const [method,path]=route.replace(/\{\w+\}/g,'2147483647').split(' ')
        await call(null,method,path,undefined,401)
        if(path.startsWith('/admin/')) await call(c,method,path,undefined,401)
    }
}

async function call(who,method,path,body,expected=200) {
    const action = method+' '+path.split('?')[0]
    const route = patterns.has(action)?action:[...patterns].find(([,re])=>re.test(action))?.[0]||action
    const headers = {}
    if(who) headers.Authorization = who.raw?who.token:'Bearer '+who.token
    if(body && !(body instanceof FormData)) {
        headers['content-type']='application/json'
        body=JSON.stringify(body)
    }
    requests++
    const res=await fetch(base+path,{method,headers,body,redirect:'error',signal:AbortSignal.timeout(12000)})
    const r=await res.json().catch(()=>({}))
    if(expected==='retired') {
        expect(r.code!==200 && (res.status===404||res.status===405||r.code>=400),'旧接口仍可写 '+action)
        return
    }
    const status=expected===401?401:200
    const valid=res.status===status && (Array.isArray(expected)?expected.includes(r.code):r.code===expected)
    expect(valid,action+' 期望 '+expected+' 实际 HTTP '+res.status+' 业务 '+r.code)
    shape(r,'msg code:int',route)
    if(valid && expected===200) {
        if(patterns.has(route)) hits.add(route)
        else expect(false,'文档未收录 '+action)
        checkResponse(route,r.data)
    }
    if(expected===200 && ['/admin/reports','/admin/users/risk/list'].includes(path.split('?')[0])) shape(r,'total:int data:array',route)
    return r
}
const get=async(u,p,c)=>(await call(u,'GET',p,undefined,c)).data
const post=async(u,p,b,c)=>(await call(u,'POST',p,b,c)).data
const put=async(u,p,b,c)=>(await call(u,'PUT',p,b,c)).data
const del=async(u,p,b,c)=>(await call(u,'DELETE',p,b,c)).data
const list=async(u,p)=>page(await get(u,p),p)
async function login(suffix) {
    const userId=prefix+suffix
    const d=await post(null,'/login',{userId,password:randomUUID()})
    shape(d,'token userInfo:object','学生登录')
    expect(d.userInfo.userId===userId,'登录身份')
    return {id:userId,token:d.token}
}
const media={contentType:'IMAGE',mediaUrl:'https://scmu-taotao.oss-cn-shanghai.aliyuncs.com/qa/demo.png'}
let category,admin,a,b,c,seq=0
function item(type) {
    return {name:'教材'+prefix+(++seq),desc:'线性代数笔记',remark:'无缺页',purpose:'期末复习',
        price:18.5,exchangeAddr:'图书馆',type,category:category.categoryName,imgUrls:[]}
}
async function publish(owner,type,extra={}) {
    const fields={...item(type),...extra}
    const d=await post(owner,'/goods',fields)
    shape(d,'goodsId:int','发布')
    return {...fields,id:d.goodsId}
}
async function detail(u,g,status,trade) {
    const d=await get(u,'/goods/'+g.id)
    shape(d,'id:int type goodsStatus imgUrls:array','商品详情')
    expect(d.id===g.id && d.type===g.type && d.goodsStatus===status && d.activeTradeId===trade,
        g.name+' 详情应为 '+status+' 关联 '+trade+' 实际 '+d.goodsStatus+' '+d.activeTradeId)
    return d
}
const search=(u,g)=>list(u,'/goods/search?keyword='+encodeURIComponent(g.name)+'&type='+g.type+'&categoryId='+category.categoryId)
const apply=(u,g,code)=>post(u,'/trade',{goodsId:g.id},code)
const act=(u,id,op,code)=>post(u,'/trade/'+id+'/'+op,undefined,code)
const review=(u,g,seller,code)=>post(u,'/evaluate/trade',{goodsId:g.id,sellerId:seller.id,goodsDescScore:5,
    communicateScore:5,totalScore:5,isAnonymous:false},code)
function trade(d,g,buyer,seller,viewer,status,evaluated=false) {
    const label=g.name+' '+status+' '+viewer.id
    shape(d,'tradeId:int goodsId:int type buyerId sellerId role tradeStatus goodsName tradePrice:number availableActions:array createTime updateTime',label)
    expect(d.goodsId===g.id && d.goodsName===g.name && d.tradePrice===g.price && d.type===g.type,label+' 商品快照')
    expect(d.buyerId===buyer.id && d.sellerId===seller.id && d.role===(viewer===buyer?'buyer':'seller') && d.tradeStatus===status,label+' 角色或状态')
    const applicant=g.type==='buy'?seller:buyer
    const allowed={
        pending:viewer===applicant?['contact','withdraw']:['contact','accept','reject'],
        trading:viewer===buyer?['contact','complete','cancel']:['contact','cancel'],
        cancelled:['detail'],completed:viewer===buyer&&!evaluated?['detail','evaluate']:['detail']
    }[status]
    expect([...d.availableActions].sort().join()===allowed.sort().join(),label+' 按钮')
    if(status==='pending') {
        shape(d,'expireTime chatId:int',label)
        expect(Date.parse(d.expireTime)-Date.parse(d.createTime)===48*3600000,label+' 48 小时')
    }
    if(status==='trading') shape(d,'acceptTime chatId:int',label)
    if(status==='completed') shape(d,'tradeTime',label)
    if(status==='cancelled') shape(d,'cancelTime cancelType cancelReason',label)
}
async function flow(type,branch) {
    const [owner,applicant]=type==='sell'?[a,b]:[b,a]
    const g=await publish(owner,type)
    const check=(d,u,status,done)=>trade(d,g,b,a,u,status,done)
    await detail(null,g,'online')
    expect(idIn(await search(applicant,g),g.id),g.name+' 可搜索')
    await apply(owner,g,400)
    let d=await apply(applicant,g)
    check(d,applicant,'pending')
    const retry=await apply(applicant,g)
    expect(d.tradeId===retry.tradeId && d.expireTime===retry.expireTime,g.name+' 重复提交不续期')
    await detail(applicant,g,'online',d.tradeId)
    await detail(c,g,'online')
    await get(c,'/trade/'+d.tradeId,403)
    await act(applicant,d.tradeId,'accept',403)
    await act(owner,d.tradeId,'withdraw',403)
    if(branch==='retry') {
        for(const op of ['withdraw','reject']) {
            const actor=op==='withdraw'?applicant:owner
            const old=d.tradeId
            check(await act(actor,old,op),actor,'cancelled')
            d=await apply(applicant,g)
            expect(d.tradeId!==old,g.name+' 重申新 ID')
            await act(owner,old,'accept',409)
        }
    }
    const id=d.tradeId
    const pending=await list(owner,'/trade?tab=pending')
    check(pending.find(x=>x.tradeId===id),owner,'pending')
    const other=await apply(c,g)
    if(branch==='race') {
        const choices=await Promise.all([id,other.tradeId].map(n=>call(owner,'POST','/trade/'+n+'/accept',undefined,[200,409])))
        expect(choices.map(x=>x.code).sort().join()==='200,409',g.name+' 并发审批唯一')
        const winner=choices.find(x=>x.code===200).data
        const actualBuyer=winner.buyerId===b.id?b:c
        const actualSeller=winner.sellerId===a.id?a:c
        const results=await Promise.all(['complete','cancel'].map((op,i)=>call(i?actualSeller:actualBuyer,'POST','/trade/'+winner.tradeId+'/'+op,undefined,[200,409])))
        expect(results.map(x=>x.code).sort().join()==='200,409',g.name+' 并发收货和取消只能成功一次')
        const final=results.find(x=>x.code===200).data.tradeStatus
        await detail(null,g,final==='completed'?'sold':'online')
        expect((await get(owner,'/trade/'+winner.tradeId)).tradeStatus===final,g.name+' 并发终态')
        return
    }
    check(await act(owner,id,'accept'),owner,'trading')
    const loser=await get(c,'/trade/'+other.tradeId)
    expect(loser.tradeStatus==='cancelled' && !!loser.cancelReason,g.name+' 未选中申请自动取消')
    for(const who of [a,b]) {
        await detail(who,g,'trading',id)
        check(await get(who,'/trade/'+id),who,'trading')
        check((await list(who,'/trade?tab=trading')).find(t=>t.tradeId===id),who,'trading')
    }
    await detail(c,g,'trading')
    await act(c,id,'cancel',403)
    await act(a,id,'complete',403)
    await apply(c,g,409)
    await review(b,g,a,404)
    expect(!idIn(await search(applicant,g),g.id),g.name+' 锁定后搜索不可见')
    expect(!idIn(await list(b,'/user/goods/bought'),g.id),g.name+' 确认前不计已购')
    expect(idIn(await list(a,'/user/goods/sell?goodsStatus=trading'),g.id),g.name+' 卖家交易中')
    if(type==='buy') expect(idIn(await list(b,'/user/goods/buy?status=trading'),g.id),g.name+' 求购交易中')
    const edit='/user/goods/'+g.id
    await put(owner,edit,g,409)
    await put(owner,edit+'/offline',undefined,409)
    await del(owner,edit,undefined,409)
    let found=false
    for(let n=1;n<=10;n++) {
        const history=await get(applicant,'/messages/'+d.chatId+'?size=50&page='+n)
        if(history.list.some(x=>x.tradeId===id && x.contentType==='TRADE_EVENT')) {found=true;break}
        if(n>=history.pages) break
    }
    expect(found,g.name+' 聊天可追溯')
    if(branch.startsWith('cancel')) {
        const actor=branch==='cancelBuyer'?b:a
        check(await act(actor,id,'cancel'),actor,'cancelled')
        await detail(null,g,'online')
        expect(idIn(await search(c,g),g.id),g.name+' 取消恢复搜索')
        expect((await get(c,'/trade/'+other.tradeId)).tradeStatus==='cancelled',g.name+' 不复活落选申请')
        const next=await apply(applicant,g)
        expect(next.tradeId!==id,g.name+' 取消后生成新 ID')
        await act(applicant,next.tradeId,'withdraw')
        return
    }
    check(await act(b,id,'complete'),b,'completed')
    await act(a,id,'cancel',409)
    await detail(null,g,'sold')
    expect(idIn(await list(a,'/user/goods/sell?goodsStatus=sold'),g.id),g.name+' 已售')
    if(type==='buy') expect(idIn(await list(b,'/user/goods/buy?status=sold'),g.id),g.name+' 求购完成')
    const bought=async()=> (await list(b,'/user/goods/bought')).find(x=>x.id===g.id)
    const row=await bought()
    expect(row?.sellerId===a.id && row?.type===type && row?.isEvaluated===false,g.name+' 已购角色')
    await review(b,g,a)
    const count=async()=> (await get(b,'/user/'+a.id+'/home')).evaluateCount
    const before=await count()
    // 文档未指定重试业务码。无论幂等成功还是冲突，都只能保留一次评价。
    await review(b,g,a,[200,400,409])
    expect((await count())===before,g.name+' 重复评价改变数量')
    expect((await bought())?.isEvaluated===true,g.name+' 评价后回显')
    check(await get(b,'/trade/'+id),b,'completed',true)
    check(await get(a,'/trade/'+id),a,'completed')
    expect((await list(b,'/trade?tab=ended&size=50')).some(t=>t.tradeId===id),g.name+' 已结束')
}

async function goods() {
    const fields=item('sell')
    const draft=await post(a,'/goods/draft',fields)
    shape(draft,'draftId','草稿')
    const p='/goods/draft/'+draft.draftId
    expect((await get(a,'/goods/draft')).draftIds.includes(draft.draftId),'草稿列表')
    expect((await get(a,p)).draft.name===fields.name,'草稿内容')
    await get(b,p,404)
    await del(a,p)
    await get(a,p,404)
    const d2=await post(a,'/goods/draft',fields)
    const g=await publish(a,'sell',{draftId:d2.draftId,desc:'线性代数'+prefix,remark:'无缺页'+prefix,purpose:'期末复习'+prefix})
    await get(a,'/goods/draft/'+d2.draftId,404)
    const other=await publish(a,'buy')
    const channel='/goods?tab=pre-order'
    expect(idIn(await list(null,channel+'&size=50'),other.id),'旧悬赏入口')
    expect(idIn(await list(null,channel+'&size=50&type=sell&categoryId='+category.categoryId),g.id),'新筛选优先')
    expect(idIn(await list(null,'/goods?category=pre-order&size=50'),other.id),'旧分类兼容')
    expect((await list(a,'/goods?type=sell&size=1')).length===1,'分页大小')
    for(const query of ['?type=invalid','?categoryId=2147483647','/search?keyword=%20','/search?keyword=ab&page=0']) await get(b,'/goods'+query,400)
    for(const keyword of ['线性代数','无缺页','期末复习']) expect(idIn(await list(null,'/goods/search?size=50&keyword='+encodeURIComponent(keyword+prefix)),g.id),keyword+' 搜索')
    const favorite='/goods/'+g.id+'/favorite'
    await post(b,favorite)
    expect(idIn(await list(b,'/user/favorites'),g.id),'收藏回显')
    await del(b,favorite)
    expect(!idIn(await list(b,'/user/favorites'),g.id),'取消收藏')
    const block='/user/'+a.id+'/blacklist'
    await post(b,block)
    expect((await list(b,'/user/blacklist')).some(x=>x.studentId===a.id),'拉黑')
    expect(!idIn(await search(b,g),g.id) && idIn(await search(null,g),g.id),'拉黑仅影响本人')
    await del(b,block)
    expect(idIn(await search(b,g),g.id),'取消拉黑')
    const path='/user/goods/'+g.id
    await put(a,path,{...fields,price:17})
    expect((await detail(b,g,'online')).price===17,'编辑改价')
    await put(a,path+'/offline')
    await detail(null,g,'offline')
    await del(a,path)
    expect(!idIn(await list(a,'/user/goods/sell?goodsStatus=offline'),g.id),'删除后不可见')
}
async function feedback() {
    const {feedbackId:id}=await post(b,'/feedback',{content:'测试反馈'+prefix})
    const p='/admin/feedback/'+id
    const rows=await list(admin,'/admin/feedback/list?size=50')
    expect(rows.some(x=>x.id===String(id) && x.is_read==='unread'),'新反馈未读')
    await get(admin,p)
    await put(admin,'/admin/feedback/mark-unread',{feedbackIds:[id]})
    await post(admin,p+'/resolve',{replyContent:'已回复'})
    const mine=async()=> (await list(b,'/feedback')).find(x=>x.id===id)
    const r=await mine()
    expect(r?.status==='processed' && r.replyContent==='已回复','学生看到回复')
    const solved='/admin/solved-items'
    shape(await get(admin,solved+'/count'),'totalCount:int goodsCount:int feedbackCount:int userCount:int','已处理统计')
    expect((await list(admin,solved+'/list?type=feedback')).some(x=>x.feedbackId===id),'已处理反馈列表')
    const result=await get(admin,solved+'/detail?type=feedback&id='+id)
    expect(result.type==='feedback','已处理详情')
    await put(admin,solved+'/revoke',{type:'feedback',id:String(id)})
    expect((await mine())?.status==='pending' && !(await mine()).replyContent,'撤销反馈')
}
async function risk() {
    const u=await login('risk')
    const p='/admin/reports'
    await post(b,'/user/'+u.id+'/report',{category:'OTHER',content:'验收举报'+prefix,imgUrls:[]})
    const rows=await get(admin,p)
    const id=rows[0].reportId
    shape(await get(admin,p+'/'+id),'reportId:int imgUrls:array tagDesc createTime','举报详情')
    const result=await put(admin,p+'/'+id+'/verify',{action:'PASS',deductScore:40})
    expect(result.targetUserId===u.id && result.status==='PROCESSED','审核属实')
    await put(admin,p+'/'+id+'/verify',{action:'PASS',deductScore:40},400)
    const risk='/admin/users/risk'
    const users=await get(admin,risk+'/list?keyword='+u.id)
    expect(users.some(x=>x.userId===u.id),'扣分后进入风险列表')
    const profile=await get(admin,risk+'/'+u.id+'/metrics')
    expect(profile.metrics.reportCount===1,'举报处理一次')
    await put(admin,risk+'/handle',{userIds:[u.id],action:'CLEAR',reason:'复核通过'})
    expect((await get(admin,risk+'/list?keyword='+u.id)).length===0,'消除风险')
}
async function audit() {
    const g=await publish(a,'sell')
    const id=(await apply(b,g)).tradeId
    const p='/admin/goods/audit'
    expect(idIn(await list(admin,p+'/list?size=50'),g.id),'巡检列表')
    await get(admin,p+'/'+g.id)
    await act(a,id,'accept')
    await put(admin,p+'/approve',{goodsIds:[g.id]})
    await detail(b,g,'trading',id)
    const h=await publish(a,'sell')
    const other=(await apply(b,h)).tradeId
    await act(a,other,'accept')
    await put(admin,p+'/reject',{goodsIds:[h.id],reason:'验收下架'})
    await detail(null,h,'offline')
    expect((await get(b,'/trade/'+other)).tradeStatus==='cancelled','驳回关闭交易')
    await act(b,id,'complete')
}
async function legacy() {
    const g=await publish(a,'sell')
    const id=(await apply(b,g)).tradeId
    for(const [who,method,path] of [[b,'POST','/messages/'+g.id+'/trade'],[b,'DELETE','/trade/request/'+g.id],
            [a,'POST','/trade/reject/'+g.id+'/'+b.id],[a,'POST','/trade/confirm/'+g.id+'/'+b.id]]) {
        await call(who,method,path,undefined,'retired')
        expect((await get(b,'/trade/'+id)).tradeStatus==='pending','旧接口改变状态 '+path)
        await detail(b,g,'online',id)
    }
    await act(b,id,'withdraw')
}
async function chat() {
    const g=await publish(a,'sell')
    const d=await post(b,'/messages/goods/'+g.id+'/contact')
    shape(d,'chatId:int sellerId created:boolean','联系卖家')
    expect((await get(b,'/goods/'+g.id+'/trade')).chatId===d.chatId,'两个联系入口共用会话')
    expect(!(await list(a,'/trade')).some(x=>x.goodsId===g.id),'私聊不生成交易')
    const p='/messages/'+d.chatId
    const m=await post(b,p,{content:'你还在吗'})
    shape(m,'id:int sendTime','消息')
    await get(c,p,403)
    expect((await list(a,'/messages')).some(x=>x.chatId===d.chatId && x.unreadCount>0),'会话未读')
    await put(a,p+'/read')
    expect((await list(a,p)).some(x=>x.id===m.id && x.isRead===true),'已读生效')
    await post(a,p+'/media',media)
    const image=await post(a,p+'/media',{...media,content:''})
    expect((await list(b,p)).some(x=>x.id===image.id && x.mediaUrl===media.mediaUrl),'媒体回显')
    await put(b,'/messages/unread/clear')
    return d.chatId
}
async function mixedFlow() {
    const u=await login('mixA'),v=await login('mixB')
    const g=await publish(u,'sell')
    const chatId=(await post(v,'/messages/goods/'+g.id+'/contact')).chatId
    let rejected=0,msgLost=0,wrong=0
    for(let n=0;n<10;n++) {
        const id=(await apply(v,g)).tradeId
        const [op,msg]=await Promise.all([call(u,'POST','/trade/'+id+'/accept'),call(v,'POST','/messages/'+chatId,{content:'交易并发 '+n})])
        if(op.code!==200) rejected++
        if(msg.code!==200) msgLost++
        const after=await get(v,'/trade/'+id)
        const info=await get(v,'/goods/'+g.id)
        const reserved=op.code===200
        if(after.tradeStatus!==(reserved?'trading':'pending') || info.goodsStatus!==(reserved?'trading':'online')) wrong++
        await act(v,id,after.tradeStatus==='trading'?'cancel':'withdraw')
    }
    console.log('聊天与同意并发 10 轮，审批失败',rejected,'消息失败',msgLost,'状态不一致',wrong)
    expect(wrong===0,'审批结果、交易和商品状态不一致')
}
async function historyPages(chatId) {
    const path='/messages/'+chatId
    const posts=[]
    for(let n=0;n<32;n++) {
        const sent=await post(b,path,{content:'验收分页 '+n})
        if(sent) posts.push(sent.id)
    }
    const first=await get(a,path+'?size=10')
    const ids=first.list.map(x=>x.id)
    for(let n=2;n<=first.pages;n++) {
        ids.push(...(await list(a,path+'?size=10&page='+n)).map(x=>x.id))
    }
    const unique=new Set(ids)
    expect(unique.size===first.total && ids.length===first.total && posts.every(x=>unique.has(x)),
        '停止发消息后翻页仍有重复或遗漏，声明 '+first.total+'，实际唯一 '+unique.size)
}
// 单独验证两端同时发送及短时间内连发。失败后继续检查成功消息的持久化。
async function concurrentChat(chatId) {
    const path='/messages/'+chatId
    const before=(await get(a,path)).total
    let sent=0, saved=0
    for(const width of [2,8]) {
        const groups=width===2?10:3
        let ok=0
        for(let round=0;round<groups;round++) {
            const responses=await Promise.all(Array.from({length:width},(_,i)=>
                post(i%2?a:b,path,{content:'双向并发 '+width+'-'+round+'-'+i})))
            ok+=responses.filter(x=>Number.isSafeInteger(x?.id)).length
        }
        console.log('聊天并发',width,'成功',ok,'/',groups*width)
        sent+=groups*width
        saved+=ok
    }
    const delta=(await get(b,path)).total-before
    console.log('聊天新增记录',delta,'/',sent)
    expect(saved===delta,'成功消息数与历史新增记录不一致')
}
async function realtime(chatId) {
    const sockets=[]
    async function connect(u) {
        const socket=new WebSocket(base.replace('http:','ws:')+'/ws/messages/websocket?token='+encodeURIComponent(u.token))
        sockets.push(socket)
        const inbox=[]
        socket.onmessage=e=>inbox.push(e.data)
        let error=false
        socket.onerror=()=>{error=true}
        async function waitFor(fn,label) {
            for(let i=0;i<100 && !error;i++) {
                const index=inbox.findIndex(fn)
                if(index!==-1) return inbox.splice(index,1)[0]
                await pause(40)
            }
            console.log('未收到',label);throw Error(label)
        }
        socket.onopen=()=>socket.send('CONNECT\naccept-version:1.2\nhost:localhost\nheart-beat:0,0\n\n\0')
        await waitFor(x=>x.includes('CONNECTED'),'STOMP CONNECT')
        for(const [i,path] of ['messages','messages/ack','errors'].entries()) {
            socket.send('SUBSCRIBE\nid:s'+i+'\ndestination:/user/queue/'+path+'\n\n\0')
        }
        const receive=async path=>{
            const frame=await waitFor(x=>x.includes('destination:/user/queue/'+path+'\n'),path)
            return JSON.parse(frame.split('\n\n')[1].split('\0')[0])
        }
        return {socket,receive,waitFor}
    }
    try {
        const sender=await connect(b),receiver=await connect(a)
        await pause(250)
        for(const [suffix,data] of [['',{content:'实时私聊'}],['/media',{...media,content:''}]]) {
            const body=JSON.stringify({chatId,receiverId:a.id,...data})
            sender.socket.send('SEND\ndestination:/app/messages/send'+suffix+'\ncontent-type:application/json\n\n'+body+'\0')
            const [sent,got]=await Promise.all([sender.receive('messages/ack'),receiver.receive('messages')])
            shape(sent,'id:int senderId receiverId chatId:int sendTime read:boolean','实时确认')
            expect(sent.id===got.id && got.chatId===chatId && got.senderId===b.id && got.receiverId===a.id,'收发一致 '+suffix)
        }
        // 媒体正文为选填。发送后必须有成功回执，不能只在传空字符串时成功。
        const body=JSON.stringify({chatId,receiverId:a.id,...media})
        sender.socket.send('SEND\ndestination:/app/messages/send/media\ncontent-type:application/json\n\n'+body+'\0')
        const frame=await sender.waitFor(x=>x.includes('destination:/user/queue/'),'媒体回执')
        if(frame.includes('destination:/user/queue/errors')) {
            const failure=JSON.parse(frame.split('\n\n')[1].split('\0')[0])
            console.log('媒体错误队列业务码',failure.code)
        }
        expect(frame.includes('destination:/user/queue/messages/ack'),'STOMP 不带 content 的媒体消息未获成功回执')
    } finally { sockets.forEach(s=>s.close()) }
}
// 仅替代外部对象存储，图片请求仍经过应用的真实 HTTP 入口。
async function files() {
    const objects=new Map()
    const server=http.createServer(async (req,res)=>{
        const key=req.url.split('?')[0]
        if(req.method==='GET' && req.url.includes('versioning')) {
            res.setHeader('content-type','application/xml')
            return res.end('<VersioningConfiguration xmlns="http://s3.amazonaws.com/doc/2006-03-01/"/>')
        }
        const parts=[]
        try { for await(const chunk of req) parts.push(chunk) } catch { res.destroy();return }
        if(req.method==='PUT') {
            const meta=Object.fromEntries(Object.entries(req.headers).filter(([k])=>k.startsWith('x-amz-meta-')))
            const raw=Buffer.concat(parts)
            const len=Number(req.headers['x-amz-decoded-content-length'])
            const start=raw.indexOf('\r\n')+2
            const content=len?raw.subarray(start,start+len):raw
            objects.set(key,{meta,content})
            const md5=require('node:crypto').createHash('md5').update(content).digest('hex')
            res.setHeader('ETag','"'+md5+'"')
        } else if(req.method==='DELETE') {
            objects.delete(key)
            res.statusCode=204
        } else if(!objects.has(key)) res.statusCode=404
        else {
            const {meta,content}=objects.get(key)
            res.writeHead(200,{...meta,'content-length':content.length,'content-type':'image/png'})
            if(req.method==='GET') res.write(content)
        }
        res.end()
    })
    await new Promise((resolve,reject)=>server.once('error',reject).listen(35936,'127.0.0.1',resolve))
    try {
        const png=Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=','base64')
        const upload=async id=>{
            const body=new FormData()
            body.append('file',new Blob([png],{type:'image/png'}),'test.png')
            if(id) body.append('uploadId',id)
            return post(a,'/file/upload/images',body)
        }
        const d=await upload()
        shape(d,'imgUrls:array','上传')
        const url=d?.imgUrls[0]
        if(url) {
            const r=await del(a,'/file/delete/images',{imageUrls:[url]})
            shape(r,'deleted:array failed:object total:int','删除图片')
            expect(r?.deleted?.includes(url) && !objects.size,'文件删除生效')
        }
        const id=randomUUID()
        const first=await upload(id),second=await upload(id)
        expect(first?.uploadId===id && first?.imgUrls[0]===second?.imgUrls[0] && objects.size===1,'幂等上传')
    } finally { server.close() }
}

async function run() {
    a=await login('a')
    b=await login('b')
    c=await login('c')
    a.raw=true
    const auth=await post(null,'/admin/login',{adminId:'qaadmin',password:process.env.QA_ADMIN_PASSWORD})
    shape(auth,'token lastLogin','管理登录')
    admin={token:auth.token}
    await scenario('受保护路由匿名访问和学生访问管理端',authMatrix)
    await scenario('登录、资料、身份隔离',async()=>{
        expect((await get(a,'/userInfo')).userId===a.id,'兼容资料')
        const me=await get(b,'/user/info')
        shape(me,'avatar studentId creditScore:int creditStar:number','个人资料')
        expect(me.studentId===b.id,'学生身份')
        expect((await get(admin,'/admin/auth/profile')).adminId==='qaadmin','管理员身份')
        await get(null,'/trade',401)
        await get({token:randomUUID()},'/trade',401)
        await get(b,'/admin/auth/profile',401)
        shape(await get(admin,'/admin/statistics/overview'),'pendingGoods:object riskUsers:object pendingFeedback:object','工作台')
        const categories=await get(null,'/goods/categories')
        for(const row of categories) shape(row,'categoryName categoryId:int showOnHome:boolean','分类')
        category=categories[0]
        await get(a,'/trade?tab=bad',400)
        await get(a,'/trade?page=0',400)
        await get(a,'/trade/2147483647',404)
    })
    await scenario('查无此商品的错误码',()=>get(a,'/goods/2147483647',404))
    await scenario('草稿、发布、筛选、收藏、黑名单、编辑、下架和删除',goods)
    await scenario('上传、删除、上传重试',files)
    let chatId
    await scenario('私聊与已读',async()=>{chatId=await chat()})
    await scenario('STOMP 双向消息与回执',()=>realtime(chatId))
    await scenario('连续消息分页无遗漏',()=>historyPages(chatId))
    await scenario('同会话双方并发发言',()=>concurrentChat(chatId))
    await scenario('私聊与同意申请并发',mixedFlow)
    await scenario('停用旧写接口',legacy)
    for(const type of ['sell','buy']) {
        for(const branch of ['complete','retry','cancelBuyer','cancelSeller','race']) {
            await scenario(type+' '+branch,()=>flow(type,branch))
        }
    }
    await scenario('两个账号按交易时间和 ID 翻页',async()=>{
        for(const u of [a,b]) {
            const all=await get(u,'/trade?size=50')
            const ids=[]
            for(let n=1;n<=Math.ceil(all.total/5);n++) {
                const rows=await list(u,'/trade?size=5&page='+n)
                expect(rows.length<=5,'交易分页条数')
                ids.push(...rows.map(x=>x.tradeId))
            }
            expect(ids.length===all.total && ids.length===new Set(ids).size,'交易分页不重不漏')
            const sorted=[...all.list].sort((x,y)=>y.updateTime.localeCompare(x.updateTime)||y.tradeId-x.tradeId)
            expect(sorted.map(x=>x.tradeId).join()===ids.join(),'交易列表排序')
        }
    })
    await scenario('评价主页',async()=>{
        const home=await get(null,'/user/'+a.id+'/home')
        shape(home,'evaluates:array evaluateCount:int avgScore:number userInfo:object goods:object','个人主页')
        expect(home.evaluateCount===4,'实际卖家应有四笔评价')
    })
    await scenario('巡检与交易锁定',audit)
    await scenario('反馈回复和撤销',feedback)
    await scenario('举报、扣分、风险与解除',risk)
    await scenario('后端辅助入口',async()=>{
        await get(a,'/goods/preference/categories')
        shape(await post(a,'/goods/cache/refresh-hot'),'refreshTime','刷新')
        shape(await get(a,'/goods/statistics'),'status','监控')
        await list(null,'/goods?tab=recommend')
        shape(await post(null,'/test-only/auth/token?userId='+prefix+'fixture'),'token userId tokenType','联调签发')
    })
    await scenario('退出后拒绝旧凭证',async()=>{
        await post(a,'/logout')
        await get(a,'/user/info',401)
        await post(admin,'/admin/logout')
        await get(admin,'/admin/auth/profile',401)
    })
}
run().catch(e=>expect(false,'初始化 '+e.name+' '+e.stack.split('\n')[1].trim())).finally(()=>{
    const missing=[...patterns.keys()].filter(k=>!hits.has(k))
    console.log('HTTP',requests,'assertions',checks,'failed checks',failedChecks,'failed labels',failures.size,'success routes',hits.size,'/',patterns.size,'run',prefix)
    if(missing.length) console.log('未验证成功',missing)
    if(failures.size || missing.length || patterns.size!==74) process.exitCode=1
})
