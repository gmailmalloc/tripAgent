import {observation} from './observe.js';
import {icon} from './icons.js';
import {escape, itinerary, message, quotation, tripLabel} from './render.js';

const $ = s => document.querySelector(s);
const $$ = s => document.querySelectorAll(s);
const root=$('#workspace'), scroll=$('#scroll'), chat=$('#messages'), input=$('#text');
const base='/api/sessions';
let sessions=[], current=null, busy=false, observing=false;
const cards=new Map();
$('#teach').onclick=()=>{
  observing=!observing;
  $('#teach').setAttribute('aria-pressed',String(observing));
  $('#teaching-note').hidden=!observing;
  if (!observing) {
    cards.clear();
    $$('.study').forEach(card=>card.remove());
  }
  position();
};

function commitObserved(session,trace) {
  const card=trace?.commit(session);
  if (card) {
    cards.forEach(previous=>previous.open=false);
    cards.set(session.messages.length-1,card);
  }
  remember(session);
}
const selectedKey='trip-agent.learning.current';

$$('[data-icon]').forEach(el => el.innerHTML=icon(el.dataset.icon));
// 采用下月的具体日期，让示例始终可以直接发送。
const today=new Date();
$$('.prompts button').forEach((button,index)=>{
  const start=new Date(today.getFullYear(),today.getMonth()+1,12+index*5);
  button.dataset.ask=button.dataset.ask.replace('{日期}',start.toLocaleDateString('zh-CN',{dateStyle:'long'}));
  button.title=button.dataset.ask;
  button.insertAdjacentHTML('beforeend',icon('arrow','arrow'));
});

const narrow = matchMedia('(max-width: 1100px)');
const mobile = matchMedia('(max-width: 855px)');
function panels(history=narrow.matches, details=mobile.matches) {
  root.classList.toggle('hide-history',history);
  root.classList.toggle('hide-itinerary',details);
  if (details && current?.pending) requestAnimationFrame(position);
  $('.scrim').hidden=!(narrow.matches && !history || mobile.matches && !details);
}
function closeDrawer() {
  panels(narrow.matches || root.classList.contains('hide-history'),
         mobile.matches || root.classList.contains('hide-itinerary'));
}
panels();
for (const query of [narrow,mobile]) query.onchange=()=>panels();
$('.scrim').onclick=closeDrawer;
document.addEventListener('keydown',e=>{if(e.key==='Escape') closeDrawer()});
$$('[data-toggle]').forEach(btn=>btn.onclick=()=>{
  const h=root.classList.contains('hide-history'), d=root.classList.contains('hide-itinerary');
  if (btn.dataset.toggle==='history') panels(!h,mobile.matches || d);
  else panels(narrow.matches || h,!d);
});

$('#context').onclick=()=>{
  panels(narrow.matches || root.classList.contains('hide-history'),false);
  $('#details').scrollTop=0;
  $('#details').focus();
};
$('#show-routes').onclick=()=>{
  $('#routes-heading').focus({preventScroll:true});
  $('#routes-heading').scrollIntoView();
};

function modal(title, text, confirm, action) {
  const dialog=$('#modal');
  $('#modal-title').textContent=title;
  $('#description').textContent=text;
  $('#cancel').hidden=!action;
  $('#accept').textContent=confirm;
  $('#accept').classList.toggle('danger',Boolean(action));
  dialog.returnValue='';
  dialog.onclose=()=>{if(dialog.returnValue==='ok') action?.()};
  dialog.showModal();
}
$('#help').onclick=()=>modal('使用 Trip Agent',
  '告诉我目的地、日期、天数、人数和房票预算。例如“2人杭州3天，预算800元，超预算允许换经济型”。\n\n'+
  '点击行程标签查看每天的景点、模拟余票与费用。可单独推荐特色饭店，推荐不会修改日程和房票预算。\n\n'+
  '模型选择查询和试算工具，Java 负责计价与校验。申请报价后，请在 5 分钟内明确确认或取消。不会真实扣费。\n\n'+
  'Enter 发送，Shift + Enter 换行。模型会收到你的对话和相关行程，请勿输入身份证、支付信息或密钥。\n\n'+
  '展开助手回复下方的“规划与执行记录”，可查看任务调整和工具结果。历史保存在本机。点击新建对话可保留原记录并重新开始；删除会同时移除该对话的本地行程和模拟订单。','知道了');

function notice(text, retry, retryLabel='刷新对话') {
  $('#notice').hidden=!text;
  $('#notice span').textContent=text || '';
  $('#retry').textContent=retryLabel;
  $('#retry').hidden=!retry;
  $('#retry').onclick=retry || null;
}
$('#dismiss').onclick=()=>notice();
function connected(value) {
  $('#status').textContent=value?'服务已连接':'连接中断';
  $('#status').classList.toggle('online',value);
}
function tick() {
  if (!current?.pending) return;
  const seconds=Math.max(0,Math.ceil(current.pending.expires_at-Date.now()/1000));
  const countdown='剩余 '+Math.floor(seconds/60)+':'+String(seconds%60).padStart(2,'0');
  $$('.time').forEach(el=>el.textContent=seconds?countdown:'已过期，请取消');
  $$('[data-decision=yes]').forEach(el=>el.disabled=busy || !seconds);
}
setInterval(tick,1000);
function controls() {
  $$('#teach,#new,#sessions button,#recovery button,[data-ask],[data-decision]').forEach(el=>el.disabled=busy || !current);
  input.disabled=busy || !current;
  input.placeholder=current?.pending?'请输入“确认”或“取消”，或使用报价按钮':'告诉我你的旅行计划，或直接调整行程…';
  $('#send').disabled=input.disabled || !input.value.trim();
  tick();
}
function fitInput() {
  input.style.height='auto';
  input.style.height=input.scrollHeight+'px';
  $('#send').disabled=busy || !current || !input.value.trim();
  if (!busy && !$('#notice').hidden && $('#retry').textContent==='重试') notice();
}
function waiting(label) {
  $('#progress').textContent=label || '';
  $('#progress').hidden=!label;
  $('#context').hidden=Boolean(label);
}
function position() {scroll.scrollTop=scroll.scrollHeight}
function historyList() {
  const filter=$('#filter').value.toLocaleLowerCase().trim();
  const area=$('#sessions');
  area.replaceChildren();
  for (const item of sessions) {
    if (!item.title.toLocaleLowerCase().includes(filter)) continue;
    const row=document.createElement('div');
    row.className='session'+(current?.id===item.id?' active':'');
    row.innerHTML='<button>'+icon('chat')+'<span>'+escape(item.title)+'</span></button>'+
      '<button class="icon-button" aria-label="删除对话" title="删除对话">'+icon('trash')+'</button>';
    row.firstChild.title=item.title;
    if (item.id===current?.id) row.firstChild.setAttribute('aria-current','true');
    row.firstChild.onclick=()=>select(item.id);
    row.lastChild.onclick=()=>modal('删除这段对话？','将删除“'+item.title+'”及其本地行程和模拟报价，删除后无法恢复。','删除',()=>removeSession(item));
    area.append(row);
  }
  if (!area.children.length) area.innerHTML='<p class="empty">没有匹配的对话</p>';
  controls();
}
$('#filter').oninput=historyList;

function paint(s) {
  if (current?.id!==s.id) { cards.clear();input.value='';fitInput() }
  current=s;
  $('#recovery').hidden=true;
  const found=sessions.find(item=>item.id===s.id);
  if (found) Object.assign(found,{title:s.title,version:s.version,updated_at:s.updated_at});
  localStorage.setItem(selectedKey,s.id);
  $('#chat-name').textContent=s.messages.length?s.title:'旅行对话';
  $('#saved').innerHTML=s.messages.length?icon('cloud')+'已保存到本机':'';
  $('#welcome').hidden=Boolean(s.messages.length);
  chat.replaceChildren(...s.messages.map((m,index)=>{
    const row=message(m.role,m.content,m.steps);
    if (m.role==='assistant' && cards.has(index)) row.querySelector('.bubble').append(cards.get(index));
    return row;
  }));
  $('#context span').textContent=tripLabel(s.trip);
  if (s.pending) chat.insertAdjacentHTML('beforeend',quotation(s.pending,true));
  $('#details').innerHTML=itinerary(s);
  $('#show-routes').hidden=!s.trip?.schedule?.length;
  $('#details').scrollTop=0;
  historyList();
  if (s.messages.length) position();
  else scroll.scrollTop=0;
}

async function request(path='',method='GET',body) {
  let res;
  try {
    res=await fetch(base+path,{method,headers:{'Content-Type':'application/json'},body:JSON.stringify(body),cache:'no-store'});
  } catch {
    connected(false);
    throw new Error('无法连接本机旅行助手，请检查服务是否启动。');
  }
  connected(res.status!==502);
  if (!res.ok) {
    const err=new Error((await res.json().catch(()=>({}))).error || '请求未完成，请重试。');
    err.status=res.status;
    throw err;
  }
  if (res.status===204) return;
  if (res.headers.get('Content-Type')?.includes('text/event-stream')) return res;
  return res.json();
}
async function loadList() {
  const response=await request();
  sessions=response.sessions;
  $('#model-name').textContent=response.model;
}
function remember(s) {
  sessions=[{id:s.id,title:s.title,updated_at:s.updated_at,version:s.version},...sessions.filter(e=>e.id!==s.id)];
  paint(s);
}
async function loadSession(id) {
  const session=await request('/'+id);
  paint(session);
  if (session.pending) return;
  const run=await request('/'+id+'/run');
  if (!run.run_id || current.id!==id) return;
  $('#recovery span').textContent='上次未完成 · '+run.text;
  $('#recovery').hidden=false;
  $('#resume-run').onclick=()=>submit(run.text,run.run_id);
  $('#discard-run').onclick=()=>interact(async()=>{
    await request('/'+id+'/run','DELETE',{version:session.version,run_id:run.run_id});
    $('#recovery').hidden=true;
  });
}
async function loadCurrent(id) {
  await loadList();
  const selected=sessions.find(s=>s.id===id) || sessions[0];
  if (selected) await loadSession(selected.id);
  else remember(await request('','POST',{}));
}
async function interact(action) {
  if (busy) return;
  busy=true;
  notice();
  controls();
  try {await action()}
  catch(error) {
    const stale=[404,409].includes(error.status);
    if (stale) {
      try {await loadCurrent(current?.id)} catch { /* 保留原始错误 */ }
    }
    if (error.uncommitted) notice(error.message,()=>submit(input.value.trim()),'重试');
    else notice(error.message,stale?null:bootstrap);
  } finally {busy=false;waiting();controls()}
}
function bootstrap(){return interact(()=>loadCurrent(current?.id || localStorage.getItem(selectedKey)))}
function select(id) {
  return interact(async()=>{
    await loadSession(id);
    input.value='';fitInput();closeDrawer();
  });
}
function removeSession({id,version}) {
  return interact(async()=>{
    await request('/'+id,'DELETE',{version});
    if (id===current.id) {input.value='';fitInput()}
    await loadCurrent(current.id);
  });
}
$('#new').onclick=()=>interact(async()=>{
  $('#filter').value='';
  const draft=sessions.find(s=>s.title==='新对话');
  const existing=draft && await request('/'+draft.id);
  if (existing && !existing.messages.length) paint(existing);
  else remember(await request('','POST',{}));
  input.value='';fitInput();closeDrawer();
});

async function readStream(res, bubble, trace) {
  const reader=res.body.pipeThrough(new TextDecoderStream()).getReader();
  let buffer='', result;
  try {
    while (true) {
      const {value,done}=await reader.read();
      if (done) break;
      buffer+=value;
      const lines=buffer.split('\n');
      buffer=lines.pop();
      for (const line of lines) {
        if (!line.startsWith('data:')) continue;
        const e=JSON.parse(line.slice(5));
        const stick=scroll.scrollHeight-scroll.scrollTop-scroll.clientHeight < 85;
        if (e.type==='observation' && e.observation) trace?.add(e.observation);
        if (e.type==='progress') waiting(e.text);
        if (e.type==='delta') {
          waiting('正在回复…');
          bubble.append(document.createTextNode(e.text));
        }
        if (e.type==='clear') bubble.textContent='';
        if (e.type==='done') result=e.session;
        if (e.type==='error') throw Object.assign(new Error(e.text),{uncommitted:true});
        if (stick) position();
      }
    }
  } finally {reader.releaseLock()}
  if (!result) throw new Error('连接中断，请刷新对话确认最后一条消息是否已保存。');
  return result;
}

function submit(text,runId) {
  text=text.trim();
  if (busy || !text || !current) return;
  if (current.pending) {
    if (text==='确认' || text==='取消') return decision(text==='确认');
    notice('请先确认或取消当前报价。');
    return;
  }
  if (text==='/reset') {$('#new').click();return}
  return interact(async()=>{
    const draft=message('assistant','');
    const body=draft.querySelector('.bubble');
    const bubble=document.createElement('div');
    body.append(bubble);
    const trace=observing ? observation(current,body,Boolean(runId)) : null;
    bubble.classList.add('stream');
    $('#welcome').hidden=true;
    chat.append(message('user',text), draft);
    $('#saved').textContent='';
    input.value='';fitInput();
    waiting('正在连接旅行助手…');
    closeDrawer();
    position();
    try {
      const data={version:current.version,text,run_id:runId};
      if (trace) data.observe=true;
      const response=await request('/'+current.id+'/messages','POST',data);
      commitObserved(await readStream(response,bubble,trace),trace);
    } catch(err) {
      paint(current);
      if (err.uncommitted) {
        try { await loadSession(current.id); } catch { /* 保留原始错误 */ }
      }
      input.value=text;fitInput();
      throw err;
    }
  }).then(()=>{if(!mobile.matches) input.focus()});
}
function decision(approved) {
  if (!current?.pending || busy) return;
  if (approved && current.pending.expires_at<=Date.now()/1000) {
    notice('报价已过期，请取消后重新获取。');return;
  }
  return interact(async()=>{
    waiting('正在处理模拟报价…');
    const s=await request('/'+current.id+'/decision','POST',{
      quote_id:current.pending.quote_id,version:current.version,approved
    });
    const trace=observing ? observation(current,document.createDocumentFragment()) : null;
    trace?.add({phase:'decision',title:'用户审批',detail:'由预订流程核对报价和会话版本，本轮不调用模型。'});
    commitObserved(s,trace);
    input.value='';fitInput();closeDrawer();
  });
}
root.addEventListener('click',e=>{
  const action=e.target.closest('[data-ask],[data-decision]');
  if (!action || action.disabled) return;
  if (action.dataset.ask) submit(action.dataset.ask);
  else decision(action.dataset.decision==='yes');
});
input.oninput=fitInput;
input.onkeydown=e=>{
  if (e.key==='Enter' && !e.shiftKey && !e.isComposing && e.keyCode!==229) {
    e.preventDefault();submit(input.value);
  }
};
$('#composer').onsubmit=e=>{e.preventDefault();submit(input.value)};
bootstrap();
