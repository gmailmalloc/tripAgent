/*
 * 只依据两份已提交的会话视图比较业务结果，图节点回执不能替代事务提交。
 */
function facts(s) {
  const t=s.trip || {};
  const price=n=>n==null ? null : '¥'+n;
  return {
    '目的地':t.destination, '出发':t.start_date, '天数':t.days, '人数':t.qty,
    '预算':price(t.budget), '住宿':s.plan?.hotel, '门票':t.ticket_name, '游览日':t.ticket_day,
    '余票':s.ticket ? (s.ticket.available ? '可售' : '不足') : null,
    '每日安排':t.schedule?.map(day=>day.attractions.join('、')).join(' / '),
    '饭店':s.restaurants?.map(item=>item.name).join('、'),
    '预订':s.pending ? '待确认' : s.order?.status,
    '房票合计':price(s.plan?.total_cny)
  };
}

export function differences(before,after) {
  const left=facts(before), right=facts(after);
  return Object.keys(left).filter(key=>(left[key] || null)!==(right[key] || null))
    .map(key=>[key,left[key] || '—',right[key] || '—']);
}

function element(type,content,style) {
  const node=document.createElement(type);
  if (style) node.className=style;
  if (content!=null) node.textContent=content;
  return node;
}

/*
 * 观察卡只活在当前页面。所有变量用纯文本展示，避免把模型或供应商的内容解释为页面元素。
 */
export function observation(before,host,resuming=false) {
  const card=element('details',null,'study');
  card.open=true;
  const summary=element('summary');
  const badge=element('span','未提交');
  const timeline=element('ol');
  const foot=element('div',null,'study-diff');
  summary.append(element('b',resuming?'教学观察 · 从断点继续':'教学观察 · 本轮执行'),badge);
  card.append(summary,timeline,foot);
  host.append(card);

  function add({phase,title,detail}) {
    const row=element('li');
    const model=phase==='intent'||phase==='model';
    row.className=model?'by-model':'by-program';
    const body=element('div');
    body.append(element('b',title),element('div',detail));
    row.append(element('span',model?'模型':'程序'),body);
    timeline.append(row);
    timeline.scrollTop=timeline.scrollHeight;
  }

  function commit(after) {
    if (after.id!==before.id || after.version<=before.version) return;
    badge.textContent='已提交 · v'+before.version+' → v'+after.version;
    const changes=differences(before,after);
    foot.append(element('b',changes.length?'已提交的变化':'行程、饭店与预订无变化'));
    for (const [key,from,to] of changes) {
      const row=element('div',null,'study-change');
      row.append(element('span',key),element('span',from),element('span','→'),element('b',to));
      foot.append(row);
    }
    if (after.plan && before.plan?.total_cny===after.plan.total_cny)
      foot.append(element('div','房票合计保持 ¥'+after.plan.total_cny));
    return card;
  }
  return {add,commit};
}
