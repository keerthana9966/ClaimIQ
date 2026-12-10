import React, { ReactNode, createContext, useContext, useEffect, useState } from 'react'
import { createRoot } from 'react-dom/client'
import { BrowserRouter, Link, NavLink, Navigate, Route, Routes, useNavigate, useParams } from 'react-router-dom'
import { QueryClient, QueryClientProvider, useQuery, useQueryClient } from '@tanstack/react-query'
import { Activity, ArrowRight, Bell, ChevronLeft, ClipboardList, FileText, LayoutDashboard, LogOut, Menu, Plus, Search, ShieldCheck, Users } from 'lucide-react'
import { Bar, BarChart, CartesianGrid, ResponsiveContainer, Tooltip, XAxis, YAxis } from 'recharts'
import { z } from 'zod'
import { api, download, refresh, request, Session, setSession, write } from './api'
import './style.css'

type Row = Record<string, string | number | boolean | null>
type Product = Row & { id: string; name: string; category: string; description: string; premium: number; coverage: number }
type Claim = Row & { id: string; status: string; product_name: string; amount: number; required_document: string }
type Overview = { totals: Row; statuses: Row[]; categories: Row[]; trend: Row[]; risk:Row[]; processing:Row[]; workload:Row[] }
const cache = new QueryClient({defaultOptions:{queries:{retry:false}}})
const SessionContext = createContext<{user:Session|null; update:(value:Session|null)=>void}>({user:null,update:()=>{}})
const useSession = () => useContext(SessionContext)
const label = (value: unknown) => String(value ?? 'Pending').toLowerCase().replaceAll('_',' ').replace(/\b\w/g, letter => letter.toUpperCase())
const rupees = (value: unknown) => new Intl.NumberFormat('en-IN',{style:'currency',currency:'INR',maximumFractionDigits:2}).format(Number(value ?? 0))
const text = (value: unknown) => String(value ?? '—')
const short = (value: unknown) => String(value).slice(0,8).toUpperCase()
const date = (value: unknown) => value ? new Date(String(value)).toLocaleDateString('en-IN',{day:'numeric',month:'short',year:'numeric'}) : '—'
const get = <T,>(path:string, enabled=true) => useQuery({queryKey:[path],queryFn:()=>api<T>(path),enabled})

function Brand() { return <div className="brand"><span><ShieldCheck size={22}/></span>ClaimIQ</div> }
function Badge({value}:{value:unknown}) { return <span className={'badge '+String(value??'pending').toLowerCase()}>{label(value)}</span> }
function Header({title,detail,action}:{title:string;detail?:string;action?:ReactNode}) {
  return <header className="page-heading"><div><h1>{title}</h1>{detail&&<p>{detail}</p>}</div>{action}</header>
}
function Empty({children}:{children:ReactNode}) { return <div className="empty"><ClipboardList size={24}/><p>{children}</p></div> }
function View<T>({query,children}:{query:{isPending:boolean;error:Error|null;data?:T};children:(data:T)=>ReactNode}) {
  if(query.isPending) return <div className="empty" role="status">Loading…</div>
  if(query.error) return <p className="error" role="alert">{query.error.message}</p>
  return <>{query.data!==undefined && children(query.data)}</>
}
function Work({children}:{children:(run:(task:()=>Promise<unknown>)=>Promise<void>,busy:boolean)=>ReactNode}) {
  const [busy,setBusy]=useState(false)
  const [message,setMessage]=useState('')
  const client=useQueryClient()
  const run=async(task:()=>Promise<unknown>)=>{
    setBusy(true);setMessage('')
    try { await task(); await client.invalidateQueries() }
    catch(error){setMessage(error instanceof Error?error.message:'Request failed')}
    finally{setBusy(false)}
  }
  return <>{message&&<p className="error" role="alert">{message}</p>}{children(run,busy)}</>
}
function Public({children}:{children:ReactNode}) {
  return <div className="public"><nav><Link to="/"><Brand/></Link><div><Link to="/catalog">Insurance plans</Link><Link className="button outline" to="/login">Sign in</Link></div></nav>{children}</div>
}
function Landing(){
  return <Public><main className="landing"><section><div className="landing-icon"><ShieldCheck size={27}/></div><h1>Insurance claims,<br/>made easier to follow.</h1><p>Manage simulated policies, submit supporting documents, and follow each review step from one workspace.</p><div className="actions"><Link className="button" to="/register">Create an account <ArrowRight size={17}/></Link><Link className="button outline" to="/catalog">Explore plans</Link></div></section><aside className="landing-card"><ShieldCheck size={30}/><h2>One place for every step</h2><ul><li>Activate a simulated policy</li><li>File a claim and attach evidence</li><li>See review updates and decisions</li></ul></aside></main></Public>
}
const credentials=z.object({email:z.email(),password:z.string().min(12).max(72)})
function Auth({register=false}:{register?:boolean}){
  const {update}=useSession()
  const navigate=useNavigate()
  return <Public><main className="auth-wrap"><section className="panel auth"><h1>{register?'Create an account':'Sign in to ClaimIQ'}</h1><p>{register?'Create a customer account to explore simulated coverage.':'Use your account to enter your workspace.'}</p>
  <Work>{(run,busy)=><form onSubmit={event=>{event.preventDefault();const fields=Object.fromEntries(new FormData(event.currentTarget));void run(async()=>{
    const result=credentials.safeParse(fields)
    if(!result.success) throw new Error('Enter a valid email and a password of 12–72 characters.')
    if(register){await write('/auth/register',fields);navigate('/login');return}
    update(await write<Session>('/auth/login',result.data));navigate('/workspace')
  })}}>
    {register&&<label>Full name<input name="name" autoComplete="name" required maxLength={100}/></label>}
    <label>Email address<input name="email" type="email" autoComplete="email" required/></label>
    <label>Password<input name="password" type="password" autoComplete={register?'new-password':'current-password'} minLength={12} required/></label>
    <button disabled={busy}>{busy?'Please wait…':register?'Create account':'Sign in'}</button>
  </form>}</Work><p>{register?<Link to="/login">Already registered? Sign in</Link>:<Link to="/register">Create a customer account</Link>}</p></section></main></Public>
}
function Catalog({inside=false}:{inside?:boolean}){
  const query=get<Product[]>('/products')
  const navigate=useNavigate()
  const content=<><Header title="Insurance plans" detail="Explore simulated cover for health, motor, travel, and home."/><View query={query}>{products=><div className="grid products">{products.map(product=><section className="panel product" key={product.id}><div className="tile"><ShieldCheck size={22}/></div><Badge value={product.category}/><h2>{product.name}</h2><p>{product.description}</p><dl><dt>Coverage</dt><dd>{rupees(product.coverage)}</dd><dt>Premium</dt><dd>{rupees(product.premium)}</dd><dt>Deductible</dt><dd>{rupees(product.deductible)}</dd></dl>{inside?<Work>{(run,busy)=><button disabled={busy} onClick={()=>void run(async()=>{await write('/policies',{productId:product.id});navigate('/workspace/policies')})}>Activate simulated policy</button>}</Work>:<Link to="/login" className="button outline">Sign in to activate</Link>}</section>)}</div>}</View></>
  return inside?content:<Public><main className="public-content">{content}</main></Public>
}
function Shell(){
  const {user,update}=useSession()
  const [open,setOpen]=useState(false)
  const nav=useNavigate()
  const notifications=get<Row[]>('/notifications',!!user)
  if(!user) return <Navigate to="/login" replace/>
  const common=[['','Overview',LayoutDashboard],['claims',user.role==='CUSTOMER'?'My claims':'Claims',ClipboardList],['notifications','Notifications',Bell]] as const
  const extras=user.role==='CUSTOMER'?[['policies','My policies',ShieldCheck],['catalog','Insurance plans',FileText],['assistant','Policy assistant',Search],['profile','Profile',Users]] as const:
    user.role==='ADMIN'?[['users','Users',Users],['products','Products',ShieldCheck],['audit','Audit log',Activity],['settings','Settings',FileText],['fraud','Fraud alerts',ShieldCheck]] as const:
    user.role==='FRAUD_ANALYST'?[['fraud','Fraud alerts',ShieldCheck]] as const:[]
  return <div className="shell"><aside className={open?'sidebar open':'sidebar'}><Link to="/workspace" onClick={()=>setOpen(false)}><Brand/></Link><div className="nav-label">{label(user.role)} workspace</div><nav>{[...common,...extras].map(([path,title,Icon])=><NavLink end={!path} key={path} to={path?'/workspace/'+path:'/workspace'} onClick={()=>setOpen(false)}><Icon size={17}/>{title}</NavLink>)}</nav><div className="side-footer"><Work>{(run,busy)=><button className="plain" disabled={busy} onClick={()=>void run(async()=>{await write('/auth/logout');update(null);nav('/login')})}><LogOut size={17}/> Sign out</button>}</Work></div></aside>
  <div className="main"><div className="top"><button className="icon mobile" aria-label="Toggle navigation" onClick={()=>setOpen(!open)}><Menu/></button><span>Insurance operations</span><div className="identity"><Link className="icon" aria-label="Notifications" to="/workspace/notifications"><Bell size={19}/>{notifications.data?.some(row=>!row.is_read)&&<i/>}</Link><span className="avatar">{user.name.slice(0,2).toUpperCase()}</span><strong>{label(user.name)}</strong></div></div>
  <main className="content"><Routes>
    <Route index element={user.role==='CUSTOMER'?<CustomerHome/>:<Analytics/>}/>
    <Route path="claims" element={<Claims/>}/><Route path="claims/:id" element={<ClaimDetail/>}/>
    <Route path="notifications" element={<Notifications/>}/>
    {user.role==='CUSTOMER'&&<><Route path="catalog" element={<Catalog inside/>}/><Route path="policies" element={<Policies/>}/><Route path="policies/:id" element={<PolicyDetail/>}/><Route path="claims/new" element={<Wizard/>}/><Route path="assistant" element={<Assistant/>}/><Route path="profile" element={<Profile/>}/></>}
    {(user.role==='FRAUD_ANALYST'||user.role==='ADMIN')&&<Route path="fraud" element={<Fraud/>}/>}
    {user.role==='ADMIN'&&<><Route path="audit" element={<Audit/>}/><Route path="users" element={<UsersPage/>}/><Route path="products" element={<ProductsAdmin/>}/><Route path="settings" element={<Settings/>}/></>}
    <Route path="*" element={<Navigate to="/workspace" replace/>}/>
  </Routes></main></div></div>
}
function CustomerHome(){
  const {user}=useSession()
  const policies=get<Row[]>('/policies')
  const claims=get<Claim[]>('/claims')
  return <><Header title={`Welcome, ${user?.name.split(' ')[0]}`} detail="Manage your coverage and see where your claims stand." action={<Link className="button" to="/workspace/claims/new"><Plus size={17}/> New claim</Link>}/><div className="grid stats">
    <div className="panel stat"><ShieldCheck size={20}/><p>Active policies</p><strong>{policies.data?.filter(row=>row.status==='ACTIVE').length??'—'}</strong></div>
    <div className="panel stat"><ClipboardList size={20}/><p>Recent claims</p><strong>{claims.data?.length??'—'}</strong></div>
    <div className="panel stat"><FileText size={20}/><p>Policy documents</p><Link to="/workspace/assistant">Ask the policy assistant <ArrowRight size={16}/></Link></div>
  </div><section className="panel section"><h2>Recent claims</h2><View query={claims}>{rows=><ClaimTable rows={rows.slice(0,5)}/>}</View></section></>
}
function Policies(){
  const query=get<Row[]>('/policies')
  return <><Header title="My policies" detail="Review your simulated policies and remaining coverage." action={<Link className="button" to="/workspace/catalog">Browse plans</Link>}/><View query={query}>{items=>items.length?<div className="grid products">{items.map(item=><section className="panel product" key={text(item.id)}><Badge value={item.status}/><h2>{text(item.name)}</h2><p>Policy {short(item.id)} · Expires {date(item.expires_on)}</p><dl><dt>Remaining cover</dt><dd>{rupees(item.remaining)}</dd></dl><Link to={text(item.id)}>View policy <ArrowRight size={16}/></Link></section>)}</div>:<Empty>Activate a plan to see it here.</Empty>}</View></>
}
function PolicyDetail(){
  const {id}=useParams()
  const query=get<Row[]>('/policies')
  return <><Link className="back" to="/workspace/policies"><ChevronLeft size={16}/> My policies</Link><View query={query}>{rows=>{const item=rows.find(row=>row.id===id);return item?<><Header title={text(item.name)} detail={'Policy '+short(item.id)} action={<Badge value={item.status}/>}/><div className="panel section"><dl>{Object.entries({Starts:date(item.starts_on),Expires:date(item.expires_on),'Remaining coverage':rupees(item.remaining),Deductible:rupees(item.deductible),'Waiting period':item.waiting_days+' days','Required evidence':item.required_document,Exclusion:item.exclusion}).map(([key,value])=><React.Fragment key={key}><dt>{key}</dt><dd>{text(value)}</dd></React.Fragment>)}</dl>{item.status==='ACTIVE'&&<Work>{(run,busy)=><button className="outline spaced" disabled={busy} onClick={()=>{
      if(window.confirm('Cancel this simulated policy?')) void run(()=>write('/policies/'+item.id+'/cancel'))
    }}>Cancel simulated policy</button>}</Work>}</div></>:<Empty>Policy unavailable.</Empty>}}</View></>
}
function ClaimTable({rows}:{rows:Claim[]}){
  if(!rows.length)return <Empty>No claims to display.</Empty>
  return <div className="table-wrap"><table><thead><tr><th>Claim</th><th>Insurance plan</th><th>Status</th><th>Claimed</th><th>Risk score</th><th>Created</th></tr></thead><tbody>{rows.map(row=><tr key={row.id}><td><Link to={'/workspace/claims/'+row.id}>CLM-{short(row.id)}</Link></td><td>{row.product_name}</td><td><Badge value={row.status}/></td><td>{rupees(row.amount)}</td><td>{text(row.risk_score)}</td><td>{date(row.created_at)}</td></tr>)}</tbody></table></div>
}
function Claims(){
  const {user}=useSession();const [page,setPage]=useState(0);const [filter,setFilter]=useState('')
  const query=get<Claim[]>('/claims?page='+page+(filter?'&status='+filter:''))
  return <><Header title={user?.role==='CUSTOMER'?'My claims':'Claims queue'} detail="Find claims and review their latest activity." action={user?.role==='CUSTOMER'&&<Link className="button" to="/workspace/claims/new"><Plus size={17}/> New claim</Link>}/><section className="panel section"><label className="small-label">Status<select value={filter} onChange={e=>{setPage(0);setFilter(e.target.value)}}><option value="">All statuses</option>{['DRAFT','SUBMITTED','DOCUMENT_VERIFICATION','UNDER_REVIEW','ADDITIONAL_INFORMATION_REQUIRED','FRAUD_REVIEW','APPROVED','PARTIALLY_APPROVED','REJECTED','SETTLED'].map(status=><option key={status} value={status}>{label(status)}</option>)}</select></label><View query={query}>{rows=><><ClaimTable rows={rows}/><div className="pager"><button className="outline" disabled={!page} onClick={()=>setPage(page-1)}>Previous</button><span>Page {page+1}</span><button className="outline" disabled={rows.length<25} onClick={()=>setPage(page+1)}>Next</button></div></>}</View></section></>
}
function Wizard(){
  const policies=get<Row[]>('/policies');const navigate=useNavigate()
  const [step,setStep]=useState(0)
  const [policyId,setPolicy]=useState('');const [incidentOn,setIncident]=useState('');const [description,setDescription]=useState('');const [amount,setAmount]=useState('')
  const [file,setFile]=useState<File|null>(null);const [draft,setDraft]=useState<Claim|null>(null);const [uploaded,setUploaded]=useState(false)
  const selected=policies.data?.find(row=>row.id===policyId)
  const steps=['Policy','Incident','Amount','Evidence','Review']
  return <><Header title="New claim" detail="Complete each step to submit a claim for review."/><ol className="steps">{steps.map((value,index)=><li key={value} className={index===step?'current':''}><span>{index+1}</span>{value}</li>)}</ol><section className="panel section wizard"><Work>{(run,busy)=><form onSubmit={event=>{event.preventDefault();if(step<4){setStep(step+1);return}void run(async()=>{
    const claim=draft??await write<Claim>('/claims',{policyId,incidentOn,description,amount:Number(amount)})
    setDraft(claim)
    if(file&&!uploaded){const body=new FormData();body.set('file',file);body.set('kind',text(selected?.required_document));await write('/claims/'+claim.id+'/documents',body);setUploaded(true)}
    await write('/claims/'+claim.id+'/submit');navigate('/workspace/claims/'+claim.id)
  })}}>
  <h2>{steps[step]}</h2>
  {step===0&&<View query={policies}>{rows=><label>Insurance policy<select required value={policyId} onChange={e=>setPolicy(e.target.value)}><option value="">Select a policy</option>{rows.filter(row=>row.status==='ACTIVE').map(row=><option key={text(row.id)} value={text(row.id)}>{text(row.name)} · {short(row.id)}</option>)}</select>{!rows.length&&<Link to="/workspace/catalog">Activate a simulated policy first</Link>}</label>}</View>}
  {step===1&&<><label>Incident date<input type="date" required value={incidentOn} max={new Date().toISOString().slice(0,10)} onChange={e=>setIncident(e.target.value)}/></label><label>Incident description<textarea required maxLength={2000} value={description} onChange={e=>setDescription(e.target.value)}/></label></>}
  {step===2&&<label>Claimed amount (INR)<input required type="number" step=".01" min=".01" max="999999999999.99" value={amount} onChange={e=>setAmount(e.target.value)}/></label>}
  {step===3&&<label>{text(selected?.required_document)}<input type="file" accept="application/pdf,image/png,image/jpeg" required={!file} onChange={e=>setFile(e.target.files?.[0]??null)}/><small>{file?.name??'PDF, PNG, or JPEG up to 8 MiB'}</small></label>}
  {step===4&&<dl><dt>Policy</dt><dd>{text(selected?.name)}</dd><dt>Incident</dt><dd>{date(incidentOn)}</dd><dt>Amount</dt><dd>{rupees(amount)}</dd><dt>Evidence</dt><dd>{file?.name}</dd></dl>}
  <div className="actions">{step>0&&!draft&&<button type="button" className="outline" onClick={()=>setStep(step-1)}>Back</button>}<button disabled={busy||(step===0&&!policyId)}>{busy?'Submitting…':step===4?'Submit claim':'Continue'}</button>{draft&&<Link to={'/workspace/claims/'+draft.id}>Open saved draft</Link>}</div></form>}</Work></section></>
}
function EvidencePreview({path,mime}:{path:string;mime:string}){
  const [url,setUrl]=useState('')
  useEffect(()=>()=>{if(url) URL.revokeObjectURL(url)},[url])
  if(mime!=='image/png' && mime!=='image/jpeg')return null
  return url?<img className="evidence-preview" src={url} alt="Uploaded invoice evidence"/>:
    <Work>{(run,busy)=><button className="outline" disabled={busy} onClick={()=>void run(async()=>{
      const response=await request(path)
      setUrl(URL.createObjectURL(new Blob([await response.arrayBuffer()],{type:mime})))
    })}>Preview image</button>}</Work>
}
function ClaimDetail(){
  const {id}=useParams();const {user}=useSession();const path='/claims/'+id
  const claim=get<Claim>(path);const timeline=get<Row[]>(path+'/timeline');const documents=get<Row[]>(path+'/documents')
  const customer=user?.role==='CUSTOMER';const reviewer=user?.role==='ADMIN'||user?.role==='CLAIMS_OFFICER'
  const eligibility=get<Row[]>(path+'/eligibility',reviewer)
  const assessment=get<{payload?:string;state?:string}>(path+'/assessment',!customer)
  const users=get<Row[]>('/admin/users',user?.role==='ADMIN')
  return <><Link className="back" to="/workspace/claims"><ChevronLeft size={16}/> Claims</Link><View query={claim}>{item=><><Header title={'Claim CLM-'+short(item.id)} detail={item.product_name+' · '+rupees(item.amount)} action={<Badge value={item.status}/>}/><div className="detail-grid"><div>
    <section className="panel section"><h2>Incident details</h2><dl><dt>Incident date</dt><dd>{date(item.incident_on)}</dd><dt>Claimed amount</dt><dd>{rupees(item.amount)}</dd><dt>Approved amount</dt><dd>{item.approved===null?'—':rupees(item.approved)}</dd></dl><p>{text(item.description)}</p></section>
    <section className="panel section"><h2>Supporting documents</h2><View query={documents}>{rows=>rows.length?<ul className="record-list">{rows.map(row=><li key={text(row.id)}><FileText size={18}/><div><strong>{text(row.name)}</strong><small>{text(row.kind)} · {row.reviewed?'Officer verified':'Unverified'}</small>{reviewer&&row.extraction&&<pre>{text(row.extraction)}</pre>}<EvidencePreview path={path+'/documents/'+row.id} mime={text(row.mime)}/>
    {reviewer&&<Work>{(run,busy)=><details><summary>Review extracted fields</summary><form onSubmit={e=>{e.preventDefault();const fields=Object.fromEntries(new FormData(e.currentTarget));void run(()=>write(path+'/documents/'+row.id,fields,'PATCH'))}}>{['invoice_number','invoice_date','merchant','total','tax','reference'].map(key=><label key={key}>{label(key)}<input name={key} defaultValue={JSON.parse(String(row.extraction??'{}'))[key]??''} maxLength={250}/></label>)}<button disabled={busy}>Save verified fields</button></form></details>}</Work>}
    </div><Work>{(run,busy)=><button className="outline" disabled={busy} onClick={()=>void run(()=>download(path+'/documents/'+row.id,text(row.name)))}>Download</button>}</Work></li>)}</ul>:<Empty>No supporting documents yet.</Empty>}</View>
    {customer&&['DRAFT','ADDITIONAL_INFORMATION_REQUIRED'].includes(item.status)&&<Work>{(run,busy)=><><form onSubmit={e=>{e.preventDefault();const body=new FormData(e.currentTarget);body.set('kind',item.required_document);void run(()=>write(path+'/documents',body))}}><label>Add evidence<input name="file" required type="file" accept="application/pdf,image/jpeg,image/png"/></label><button disabled={busy}>Upload</button></form><button className="spaced" disabled={busy} onClick={()=>void run(()=>write(path+'/submit'))}>Submit for review</button></>}</Work>}</section>
    {reviewer&&<section className="panel section"><h2>Eligibility report</h2><View query={eligibility}>{rows=>rows.length?<ul className="record-list">{rows.map(row=><li key={text(row.rule_id)}><div><strong>{label(row.rule_id)}</strong><small>{text(row.explanation)}</small></div><Badge value={row.passed?'PASSED':'REVIEW'}/></li>)}</ul>:<Empty>Eligibility checks run at submission.</Empty>}</View></section>}
    {!customer&&<section className="panel section"><h2>Fraud assessment</h2><View query={assessment}>{row=>{if(!row.payload)return <Empty>Assessment {label(row.state).toLowerCase()}.</Empty>;const result=JSON.parse(row.payload) as {score:number;category:string;model_version:string;explanation:string;factors:{feature:string;log_odds_contribution:number}[]};return <><div className="actions"><strong>{result.score} / 100</strong><Badge value={result.category}/><small>{result.model_version}</small></div><p>{result.explanation}</p><ul className="record-list">{result.factors.map(factor=><li key={factor.feature}>{label(factor.feature)}<strong>{factor.log_odds_contribution.toFixed(3)}</strong></li>)}</ul></>}}</View></section>}
  </div><div><section className="panel section"><h2>Claim timeline</h2><View query={timeline}>{rows=><ol className="timeline">{rows.map((row,index)=><li key={index}><strong>{label(row.status)}</strong><small>{date(row.created_at)}</small><p>{text(row.reason)}</p></li>)}</ol>}</View></section>
    {reviewer&&<Work>{(run,busy)=><>
    {user?.role==='ADMIN'&&['SUBMITTED','DOCUMENT_VERIFICATION','UNDER_REVIEW','ADDITIONAL_INFORMATION_REQUIRED','FRAUD_REVIEW'].includes(item.status)&&<section className="panel section"><h2>Assign officer</h2><form onSubmit={e=>{e.preventDefault();const data=Object.fromEntries(new FormData(e.currentTarget));void run(()=>write(path+'/assign',data))}}><label>Claims officer<select name="officerId" required defaultValue={text(item.officer_id)}><option value="">Select an officer</option>{users.data?.filter(row=>row.role==='CLAIMS_OFFICER').map(row=><option value={text(row.id)} key={text(row.id)}>{text(row.email)}</option>)}</select></label><button disabled={busy}>Assign</button></form></section>}
    {item.status==='UNDER_REVIEW'&&<section className="panel section"><h2>Record decision</h2><form onSubmit={e=>{e.preventDefault();const data=Object.fromEntries(new FormData(e.currentTarget));void run(()=>write(path+'/decision',{...data,amount:Number(data.amount)}))}}><label>Decision<select name="status"><option>APPROVED</option><option>PARTIALLY_APPROVED</option><option>REJECTED</option></select></label><label>Approved amount (INR)<input type="number" name="amount" min="0" step=".01" required/></label><label>Decision reason<textarea name="reason" required maxLength={2000}/></label><button disabled={busy}>Save decision</button></form></section>}
    {item.status==='UNDER_REVIEW'&&<section className="panel section"><h2>Request information</h2><form onSubmit={e=>{e.preventDefault();const data=Object.fromEntries(new FormData(e.currentTarget));void run(()=>write(path+'/request-information',data))}}><label>What should the customer provide?<textarea name="reason" required maxLength={2000}/></label><button className="outline" disabled={busy}>Send request</button></form></section>}
    {['APPROVED','PARTIALLY_APPROVED'].includes(item.status)&&<section className="panel section"><h2>Simulated settlement</h2><button disabled={busy} onClick={()=>void run(()=>write(path+'/settle'))}>Settle claim</button></section>}
    </>}</Work>}
  </div></div></>}</View></>
}
function Analytics(){
  const [filters,setFilters]=useState<Record<string,string>>({})
  const queryString=new URLSearchParams(Object.entries(filters).filter(([,v])=>v)).toString()
  const query=get<Overview>('/analytics/overview?'+queryString)
  const edit=(key:string,value:string)=>setFilters({...filters,[key]:value})
  return <><Header title="Operations overview" detail="Track workload, decisions, and claim amounts across your workspace."/><section className="panel filters"><label>From<input type="date" value={filters.from??''} onChange={e=>edit('from',e.target.value)}/></label><label>Through<input type="date" value={filters.to??''} onChange={e=>edit('to',e.target.value)}/></label><label>Category<select value={filters.category??''} onChange={e=>edit('category',e.target.value)}><option value="">All categories</option>{['HEALTH','MOTOR','HOME','TRAVEL'].map(x=><option key={x} value={x}>{label(x)}</option>)}</select></label><label>Status<select value={filters.status??''} onChange={e=>edit('status',e.target.value)}><option value="">All statuses</option>{['SUBMITTED','UNDER_REVIEW','FRAUD_REVIEW','APPROVED','PARTIALLY_APPROVED','REJECTED','SETTLED'].map(x=><option key={x} value={x}>{label(x)}</option>)}</select></label><label>Minimum risk<input type="number" min="0" max="100" value={filters.minRisk??''} onChange={e=>edit('minRisk',e.target.value)}/></label><Work>{(run,busy)=><button className="outline" disabled={busy} onClick={()=>void run(()=>download('/analytics/export?'+queryString,'claimiq-claims.csv'))}>Export CSV</button>}</Work></section>
  <View query={query}>{data=><><div className="grid stats">{Object.entries(data.totals).map(([key,value])=><section className="panel stat" key={key}><Activity size={19}/><p>{label(key)}</p><strong>{key==='total_claimed'||key==='total_approved'?rupees(value):key==='approval_rate'?value+'%':key==='avg_processing_hours'?Number(value).toFixed(2)+' h':text(value)}</strong></section>)}</div><div className="grid charts"><Chart title="Claims by category" rows={data.categories}/><Chart title="Claims by status" rows={data.statuses}/><Chart title="Fraud risk distribution" rows={data.risk}/><Chart title="Officer workload" rows={data.workload}/><Chart title="Average review hours" rows={data.processing} series={[{key:"count",name:"Hours",color:"#5662e8"}]}/><Chart title="Claimed and approved amounts" rows={data.trend.map(row=>({...row,label:row.yr+'-'+String(row.mo).padStart(2,'0')}))} series={[{key:"amount",name:"Claimed (INR)",color:"#5662e8"},{key:"approved",name:"Approved (INR)",color:"#229471"}]}/><Chart title="Monthly claims" rows={data.trend.map(row=>({...row,label:row.yr+'-'+String(row.mo).padStart(2,'0')}))}/></div></>}</View></>
}
function Chart({title,rows,series=[{key:"count",name:"Claims",color:"#5662e8"}]}:{title:string;rows:Row[];series?:{key:string;name:string;color:string}[]}){
  return <section className="panel section chart"><h2>{title}</h2>{rows.length?<ResponsiveContainer width="100%" height={235}><BarChart data={rows.map(row=>({...row,label:label(row.label)}))}><CartesianGrid stroke="#e9edf5" vertical={false}/><XAxis dataKey="label" tick={{fontSize:11}}/><YAxis tick={{fontSize:11}}/><Tooltip/>{series.map(item=><Bar isAnimationActive={false} key={item.key} dataKey={item.key} name={item.name} fill={item.color} radius={[5,5,0,0]}/>)}</BarChart></ResponsiveContainer>:<Empty>No matching data.</Empty>}</section>
}
function Notifications(){
  const query=get<Row[]>('/notifications')
  return <><Header title="Notifications" detail="Updates about policies and claims."/><section className="panel section"><Work>{(run,busy)=><><button className="outline" disabled={busy||!query.data?.some(row=>!row.is_read)} onClick={()=>void run(()=>write('/notifications/read-all'))}>Mark all as read</button><View query={query}>{rows=>rows.length?<ul className="record-list">{rows.map(row=><li key={text(row.id)}><Bell size={17}/><div><strong>{text(row.message)}</strong><small>{date(row.created_at)}</small></div>{!row.is_read&&<button disabled={busy} className="outline" onClick={()=>void run(()=>write('/notifications/'+row.id+'/read',undefined,'PATCH'))}>Mark read</button>}</li>)}</ul>:<Empty>You’re caught up.</Empty>}</View></>}</Work></section></>
}
function Profile(){
  const me=get<Row>('/auth/me')
  return <><Header title="Profile settings"/><section className="panel section wizard"><View query={me}>{row=><Work>{(run,busy)=><form onSubmit={e=>{e.preventDefault();const fields=Object.fromEntries(new FormData(e.currentTarget));void run(()=>write('/auth/me',fields,'PATCH'))}}><label>Email<input value={text(row.email)} disabled/></label><label>Full name<input name="name" defaultValue={text(row.name)} required maxLength={100}/></label><button disabled={busy}>Save profile</button></form>}</Work>}</View></section></>
}
function Assistant(){
  const [session,setChat]=useState<string|null>(null)
  const [mode,setMode]=useState('RETRIEVAL_ONLY')
  const [sources,setSources]=useState<{source:string;page:number}[]>([])
  const sessions=get<Row[]>('/assistant/sessions')
  const messages=get<Row[]>('/assistant/sessions/'+session,!!session)
  function changeSession(id:string|null){
    setChat(id)
    setMode('RETRIEVAL_ONLY')
    setSources([])
  }
  return <>
    <Header title="ClaimIQ Copilot" detail="Look up coverage terms and document requirements in policy schedules." action={<Badge value={mode}/>}/>
    <div className="detail-grid reversed">
      <section className="panel section">
        <h2>Conversations</h2>
        <button className="outline" onClick={()=>changeSession(null)}>New conversation</button>
        <View query={sessions}>{rows=><ul className="record-list">{rows.map(row=><li key={text(row.id)}>
          <button className="outline" onClick={()=>changeSession(text(row.id))}>{text(row.title)}</button>
        </li>)}</ul>}</View>
      </section>
      <section className="panel section">
        <h2>Policy assistant</h2>
        {session?<View query={messages}>{rows=><div className="messages">{rows.map((row,index)=><div key={index} className={row.speaker==='CUSTOMER'?'message customer':'message'}>
          <strong>{label(row.speaker)}</strong><p>{text(row.content)}</p>
        </div>)}</div>}</View>:<Empty>Try asking what documents a health claim requires.</Empty>}
        {sources.length>0&&<details><summary>Sources for the latest answer</summary><ul>{sources.map((item,index)=><li key={index}>{item.source} · p. {item.page}</li>)}</ul></details>}
        <Work>{(run,busy)=><form onSubmit={e=>{
          e.preventDefault()
          const form=e.currentTarget
          const fields=new FormData(form)
          void run(async()=>{
            const reply=await write<{sessionId:string;mode:string;sources:{source:string;page:number}[]}>('/assistant/chat',
              {sessionId:session,question:fields.get('question'),useProvider:fields.has('useProvider')})
            setChat(reply.sessionId)
            setMode(reply.mode)
            setSources(reply.sources)
            form.reset()
          })
        }}>
          <label>Your question<textarea name="question" required maxLength={800}/></label>
          <label className="check"><input type="checkbox" name="useProvider"/> Allow the configured AI provider to receive this question and public catalog excerpts</label>
          <button disabled={busy}>Ask Copilot</button>
        </form>}</Work>
      </section>
    </div>
  </>
}
function Fraud(){
  const [minimum,setMinimum]=useState(0);const [selected,setSelected]=useState<Row|null>(null)
  const alerts=get<Row[]>('/fraud/alerts?minimumRisk='+minimum)
  const notes=get<Row[]>('/fraud/alerts/'+selected?.id+'/notes',!!selected)
  return <><Header title="Fraud alerts" detail="Investigate model signals and return reviewed claims to an officer."/><div className="detail-grid"><section className="panel section"><label className="small-label">Minimum risk<input type="number" min="0" max="100" value={minimum} onChange={e=>setMinimum(Number(e.target.value))}/></label><View query={alerts}>{rows=>rows.length?<ul className="record-list">{rows.map(row=><li key={text(row.id)}><div><button className="outline" onClick={()=>setSelected(row)}>CLM-{short(row.claim_id)}</button><small>{rupees(row.amount)} · Risk {text(row.risk_score)}</small></div><Badge value={row.status}/></li>)}</ul>:<Empty>No matching fraud alerts.</Empty>}</View></section><section className="panel section"><h2>Investigation</h2>{selected?<><Link to={'/workspace/claims/'+selected.claim_id}>Open claim and model factors <ArrowRight size={15}/></Link><View query={notes}>{rows=><ul className="record-list">{rows.map(row=><li key={text(row.id)}><div>{text(row.note)}<small>{date(row.created_at)}</small></div></li>)}</ul>}</View>{(alerts.data?.find(row=>row.id===selected.id)?.status??selected.status)!=='RESOLVED'&&<Work>{(run,busy)=><form onSubmit={e=>{e.preventDefault();const fields=Object.fromEntries(new FormData(e.currentTarget));void run(()=>write('/fraud/alerts/'+selected.id+'/'+fields.action,{reason:fields.reason}))}}><label>Investigation note<textarea name="reason" required maxLength={2000}/></label><label>Action<select name="action" aria-label="Investigation action"><option value="investigate">Record investigation</option><option value="resolve">Resolve alert</option></select></label><button disabled={busy}>Save</button></form>}</Work>}</>:<Empty>Select an alert to review.</Empty>}</section></div></>
}
function Audit(){
  const [action,setAction]=useState('')
  const query=get<Row[]>('/admin/audit-logs'+(action?'?action='+encodeURIComponent(action):''))
  return <><Header title="Audit log" detail="Review recent changes, assignments, and automated assessments."/><section className="panel section"><label className="small-label">Action<select value={action} onChange={e=>setAction(e.target.value)}><option value="">All actions</option>{['CLAIM_STATUS','CLAIM_ASSIGNED','FRAUD_ASSESSED','DOCUMENT_REVIEWED','ROLE_CHANGED','POLICY_ACTIVATED'].map(x=><option key={x}>{x}</option>)}</select></label><View query={query}>{rows=>rows.length?<ul className="record-list">{rows.map(row=><li key={text(row.id)}><div><strong>{label(row.action)} · {short(row.resource_id)}</strong><small>{text(row.detail)}</small></div><span>{label(row.actor_role)} · {date(row.created_at)}</span></li>)}</ul>:<Empty>No audit records match.</Empty>}</View></section></>
}
function UsersPage(){
  const [page,setPage]=useState(0);const query=get<Row[]>('/admin/users?page='+page);const {user}=useSession()
  return <><Header title="User management"/><section className="panel section"><View query={query}>{rows=><><ul className="record-list">{rows.map(row=><li key={text(row.id)}><div><strong>{text(row.name)}</strong><small>{text(row.email)}</small></div><Work>{(run,busy)=><form className="inline" onSubmit={e=>{e.preventDefault();const data=Object.fromEntries(new FormData(e.currentTarget));void run(()=>write('/admin/users/'+row.id+'/roles',data,'PATCH'))}}><select aria-label={'Role for '+row.email} name="role" defaultValue={text(row.role)} disabled={row.id===user?.id}>{['CUSTOMER','CLAIMS_OFFICER','FRAUD_ANALYST','ADMIN'].map(role=><option key={role} value={role}>{label(role)}</option>)}</select>{row.id!==user?.id&&<button className="outline" disabled={busy}>Save</button>}</form>}</Work></li>)}</ul><div className="pager"><button disabled={!page} className="outline" onClick={()=>setPage(page-1)}>Previous</button><span>Page {page+1}</span><button disabled={rows.length<50} className="outline" onClick={()=>setPage(page+1)}>Next</button></div></>}</View></section></>
}
function ProductsAdmin(){
  const query=get<Product[]>('/products')
  return <><Header title="Insurance products"/><div className="detail-grid"><section className="panel section"><h2>Catalog</h2><View query={query}>{rows=><ul className="record-list">{rows.map(row=><li key={row.id}><div><strong>{row.name}</strong><small>{row.description}</small></div><Badge value={row.category}/></li>)}</ul>}</View></section><section className="panel section"><h2>Add product</h2><Work>{(run,busy)=><form onSubmit={e=>{e.preventDefault();const form=e.currentTarget;const values=Object.fromEntries(new FormData(form));void run(async()=>{await write('/products',values);form.reset()})}}>
  <label>Category<select name="category">{['HEALTH','MOTOR','TRAVEL','HOME'].map(category=><option key={category}>{category}</option>)}</select></label>
  {['name','description','requiredDocument','exclusion'].map(key=><label key={key}>{key==='requiredDocument'?'Required document':label(key)}<input name={key} required/></label>)}
  {['coverage','premium','deductible','waitingDays','durationDays'].map(key=><label key={key}>{key.replace(/([A-Z])/g,' $1').replace(/^./,value=>value.toUpperCase())}<input type="number" name={key} min="0" step={key.endsWith('Days')?'1':'.01'} required/></label>)}<button disabled={busy}>Create product</button></form>}</Work></section></div></>
}
function Settings(){
  const query=get<Row[]>('/admin/settings')
  return <><Header title="Business rule settings" detail="Thresholds apply to future claim processing."/><section className="panel section"><View query={query}>{rows=><ul className="record-list">{rows.map(row=><li key={text(row.name)}><strong>{label(row.name)}</strong><Work>{(run,busy)=><form className="inline" onSubmit={e=>{e.preventDefault();const value=Number(new FormData(e.currentTarget).get('value'));void run(()=>write('/admin/settings/'+row.name,{value},'PATCH'))}}><input type="number" name="value" aria-label={label(row.name)} min="1" max={row.name==='high_risk'?100:365} defaultValue={text(row.setting_value)} required/><button className="outline" disabled={busy}>Save</button></form>}</Work></li>)}</ul>}</View></section></>
}
function App(){
  const [user,store]=useState<Session|null>(null);const [loading,setLoading]=useState(true)
  useEffect(()=>{void refresh().then(value=>{store(value);setLoading(false)})},[])
  const update=(value:Session|null)=>{cache.clear();setSession(value);store(value)}
  if(loading)return <div className="empty" role="status">Loading ClaimIQ…</div>
  return <SessionContext.Provider value={{user,update}}><Routes><Route path="/" element={<Landing/>}/><Route path="/catalog" element={<Catalog/>}/><Route path="/login" element={user?<Navigate to="/workspace" replace/>:<Auth/>}/><Route path="/register" element={<Auth register/>}/><Route path="/workspace/*" element={<Shell/>}/><Route path="*" element={<Navigate to="/" replace/>}/></Routes></SessionContext.Provider>
}
createRoot(document.getElementById('root')!).render(<QueryClientProvider client={cache}><BrowserRouter><App/></BrowserRouter></QueryClientProvider>)
