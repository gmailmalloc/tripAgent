import {icon} from './icons.js';

export const escape = value => String(value ?? '').replace(/[&<>"']/g, c => (
  {'&':'&amp;', '<':'&lt;', '>':'&gt;', '"':'&quot;', "'":'&#39;'}[c]));
const money = value => value == null || !Number.isFinite(Number(value))
  ? '待核价' : '¥' + Number(value).toLocaleString('zh-CN');

// 只渲染允许的文本格式。用户及模型给出的 HTML、图片或脚本一律作为文本。
function inline(text) {
  return escape(text).replace(/\*\*([^*]+)\*\*/g,'<strong>$1</strong>')
                     .replace(/\x60([^\x60]+)\x60/g,'<code>$1</code>');
}
function markdown(text) {
  const lines = text.replaceAll('\r','').split('\n');
  const parts = [];
  let list = '';
  function closeList() {
    if (list) parts.push('</'+list+'>');
    list = '';
  }
  for (let n=0; n<lines.length; n++) {
    const row = lines[n].trim();
    const match = row.match(/^([-*+] |\d+[.、] )(.+)/);
    if (match) {
      const tag = /^\d/.test(match[1]) ? 'ol' : 'ul';
      if (tag !== list) { closeList(); list = tag; parts.push('<'+tag+'>'); }
      parts.push('<li>'+inline(match[2])+'</li>');
      continue;
    }
    closeList();
    if (!row) continue;
    if (/^\x60{3}/.test(row)) {
      const code = [];
      while (++n<lines.length && !/^\s*\x60{3}/.test(lines[n])) code.push(lines[n]);
      parts.push('<pre>'+escape(code.join('\n'))+'</pre>');
    } else if (row.includes('|') && /^\s*\|?\s*:?-{2,}[-: |]+$/.test(lines[n+1]||'')) {
      const cells = (line,tag) => '<tr>'+line.trim().replace(/^\||\|$/g,'').split('|')
        .map(t => '<'+tag+'>'+inline(t.trim())+'</'+tag+'>').join('')+'</tr>';
      parts.push('<div class="table-wrap"><table><thead>'+cells(row,'th')+'</thead><tbody>');
      n++;
      while (n+1<lines.length && lines[n+1].includes('|')) parts.push(cells(lines[++n],'td'));
      parts.push('</tbody></table></div>');
    } else if (/^#{1,6}\s/.test(row)) {
      parts.push('<h3>'+inline(row.replace(/^#+\s*/,''))+'</h3>');
    } else if (/^-{3,}$/.test(row)) {
      parts.push('<hr>');
    } else parts.push('<p>'+inline(row)+'</p>');
  }
  closeList();
  return parts.join('');
}

// Steps 只展示模型发布的任务名和程序生成的工具摘要，使用纯文本节点。
function executionSteps(steps) {
  const panel=document.createElement('details');
  panel.className='execution';
  const summary=document.createElement('summary');
  const summaryText=document.createElement('span');
  summaryText.textContent='规划与执行记录 · '+steps.length+' 步';
  summary.append(summaryText);
  const track=document.createElement('ol');
  for (const step of steps) {
    const line=document.createElement('li');
    const label=document.createElement('b');
    label.textContent=step.label;
    line.append(label);
    if (step.tasks?.length) {
      const tasks=document.createElement('p');
      tasks.textContent=step.tasks.join(' → ');
      line.append(tasks);
    }
    if (step.result) {
      const result=document.createElement('p');
      result.textContent=step.result;
      line.append(result);
    }
    track.append(line);
  }
  panel.append(summary,track);
  return panel;
}

export function message(role,content,steps) {
  const row = document.createElement('div');
  row.className = 'message '+role;
  const body = document.createElement('div');
  body.className = 'bubble';
  if (role==='assistant') {
    const avatar = document.createElement('img');
    avatar.src = '/mark.svg';
    avatar.alt = '旅行助手';
    row.append(avatar);
    body.innerHTML = markdown(content);
    if (steps?.length) body.append(executionSteps(steps));
  } else body.textContent = content;
  row.append(body);
  return row;
}

function price(label,value,info) {
  return '<div class="money"><span>'+escape(label)+
    (info?'<small class="conditions">'+escape(info)+'</small>':'')+'</span><b>'+escape(value)+'</b></div>';
}

function duration(t) {
  if (!t.days) return '';
  return t.days+' 天'+(t.days>1?' '+(t.days-1)+' 晚':'');
}

export function tripLabel(t) {
  return [t?.destination,t && duration(t),t?.qty && t.qty+' 人'].filter(Boolean).join(' · ') || '查看行程';
}

function dateAt(t, day) {
  if (!t.start_date) return '';
  const date=new Date(t.start_date+'T00:00:00Z');
  date.setUTCDate(date.getUTCDate()+day-1);
  return date.toISOString().slice(0,10);
}

function draft(t) {
  const fields=[
    ['pin','目的地',t.destination],
    ['date','出发日期',t.start_date],
    ['map','天数',duration(t)],
    ['people','出行人数',t.qty && t.qty+' 人'],
    ['wallet','房票预算',t.budget==null?'':money(t.budget)]
  ];
  const rows=fields.map(([name,label,value])=>
    '<div class="field"><i class="small-icon">'+icon(name)+'</i><span>'+label+'</span>'+
    '<b class="'+(value?'ready':'')+'">'+escape(value || '待补充')+'</b></div>').join('');
  return '<h3 class="detail-heading">出行信息</h3><div class="panel fields">'+rows+'</div>';
}

export function quotation(q, inline=false) {
  return '<div class="panel quote'+(inline?' inline':'')+'">'+
    '<h3>模拟报价<span class="time"></span></h3>'+
    (q.hotel?price(q.hotel,money(q.hotel_cny),q.check_in+' 入住 · '+q.nights+' 晚'):'')+
    (q.product?price(q.product+' × '+q.qty,money(q.ticket_cny),q.date):'')+
    '<div class="money total">确认金额<b>'+money(q.total_cny)+'</b></div>'+
    '<div class="conditions">仅模拟酒店与门票预订，不会实际扣费。</div>'+
    '<div class="quote-actions"><button data-decision="no">取消</button>'+
    '<button data-decision="yes" class="primary">确认模拟预订</button></div></div>';
}

function cost(t, plan) {
  const balance=t.budget==null ? null : t.budget-plan.total_cny;
  return '<h3 class="detail-heading">房票试算<span>全员合计</span></h3><div class="panel budget">'+
    price(plan.hotel || '当日往返',money(plan.hotel_cny))+
    price(t.ticket_name || '未指定门票',money(plan.ticket_cny))+
    '<hr><div class="money total">酒店与门票<b>'+money(plan.total_cny)+'</b></div>'+
    (balance==null ? '<small class="conditions">尚未设置预算上限</small>' :
      price('房票预算',money(t.budget))+'<div class="money '+(balance<0?'over':'balance')+'">'+
      (balance<0?'超出预算':'预算剩余')+'<b>'+money(Math.abs(balance))+'</b></div>')+'</div>';
}

function days(t) {
  return '<h3 class="detail-heading" id="routes-heading" tabindex="-1">每日景点<span>按天安排</span></h3>'+
    '<div class="panel">'+t.schedule.map(day=>'<div class="day"><i class="day-index">'+escape(day.day)+'</i>'+
      '<b>第 '+escape(day.day)+' 天<span>'+escape(dateAt(t,day.day))+'</span></b>'+
      '<small>'+day.attractions.map(escape).join(' · ')+'</small></div>').join('')+'</div>';
}

function restaurants(list) {
  if (!list?.length) return '';
  return '<h3 class="detail-heading">特色饭店<span>独立推荐 · 不计费</span></h3><div class="panel">'+
    list.map(r=>'<div class="item"><i class="small-icon">'+icon('meal')+'</i><div><b>'+escape(r.name)+
      '</b><small>'+escape(r.specialty)+' · '+escape(r.flavor)+'</small></div></div>').join('')+'</div>';
}

export function itinerary(s) {
  const t=s.trip || {}, plan=s.plan, ticket=s.ticket;
  const booked=s.order?.status==='CONFIRMED';
  const info=[t.start_date,t.qty && t.qty+' 人'].filter(Boolean).join(' · ');
  let html='<div class="destination"><h3>'+escape(t.destination || '我的旅行')+
    (t.days?'<small>'+escape(duration(t))+'</small>':'')+'</h3><p>'+escape(info || '随时补充你的出行条件')+'</p></div>';
  if (s.pending) html+=quotation(s.pending);
  if (s.order) html+='<div class="panel quote badge">'+(booked?'已模拟预订 · '+money(s.order.total_cny):'已取消本次报价')+'</div>';
  const foodFirst=s.messages.at(-1)?.steps?.some(step=>step.tasks?.includes('RECOMMEND_FOOD'));
  if (foodFirst) html+=restaurants(s.restaurants);
  if (t.schedule?.length) html+=days(t);
  else html+=draft(t);
  if (plan) html+=cost(t,plan);
  if (t.ticket_name) {
    const status=booked?'已模拟预订':!ticket?'未查票':ticket.available?'可售 · 未锁票':'余票不足';
    html+='<h3 class="detail-heading">门票<span>'+status+'</span></h3><div class="panel">'+
      price(t.ticket_name, ticket ? money(ticket.unit_cny)+' / 人':'待核实',dateAt(t,t.ticket_day))+'</div>';
  }
  if (!s.pending && !booked && t.destination) {
    const canQuote=plan?.feasible && plan.total_cny>0 && t.start_date && (!t.ticket_name || ticket?.available);
    html+='<div class="booking-actions">'+
      (t.ticket_name && t.start_date && t.qty ? '<button class="ticket-action" data-ask="查询当前门票余量">查余票</button>':'')+
      (canQuote?'<button class="big-action" data-ask="请按当前方案申请模拟报价">申请模拟报价</button>':'')+
      '</div>';
  }
  if (!foodFirst) html+=restaurants(s.restaurants);
  if (t.destination && !s.pending)
    html+='<div class="booking-actions"><button class="ticket-action" data-ask="请按我的偏好推荐当地特色饭店">推荐特色饭店</button></div>';
  return html+'<p class="draft-note">模拟数据 · 房票预算仅含酒店与门票。展开对话里的执行记录可查看工具结果。</p>';
}
