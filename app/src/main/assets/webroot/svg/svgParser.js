// Converts between the editor's JSON doc-tree and live/serialized SVG.
// No DOM-target state of its own (container, doc, page size are passed in),
// so it stays reusable/testable independent of the editor UI.
class SvgParser {
  constructor({ svgNS = "http://www.w3.org/2000/svg", nextId, resetIds } = {}){
    this.svgNS = svgNS;
    this.nextId = nextId || (()=>'n'+Math.random().toString(36).slice(2));
    this.resetIds = resetIds || (()=>{});
  }

  // JSON node -> live SVG element (recursive). node.id is internal bookkeeping
  // only (drives data-id, used for lookups/selection) and is never rendered as
  // a real attribute — the SVG "id" attribute, if any, lives in node.attrs.id
  // like any other attribute and flows through El() with the rest of attrs.
  renderNode(node){
    const el = new El(node.type, node.attrs||{});
    el.dataset.id = node.id;
    if (node.type==='text' && node.text!==undefined) el.text(node.text);
    (node.children||[]).forEach(c=>el.appendChild(this.renderNode(c)));
    return el;
  }

  // Replace container's rendered [data-id] children with a fresh render of `children`
  renderInto(children, container){
    container.querySelectorAll(':scope>[data-id]').forEach(el=>el.remove());
    children.forEach(n=>container.appendChild(this.renderNode(n)));
  }

  // Live SVG element -> JSON node (recursive). Always assigns a fresh internal
  // id via nextId() (never taken from the source markup); the source's own
  // "id" attribute, if any, is copied into attrs like any other attribute.
  parseElement(el){
    const node = { id:this.nextId(), type:el.tagName, name:el.getAttribute('id')||el.tagName, attrs:{} };
    for (const attr of el.attributes) node.attrs[attr.name] = attr.value;
    const kids = [...el.children].map(c=>this.parseElement(c));
    if (kids.length) node.children = kids;
    else if (el.textContent.trim()) node.text = el.textContent.trim();
    return node;
  }

  // SVG source text -> {w, h, children}, or null if the text doesn't parse
  parseSvgText(svgText, { defaultW, defaultH, skipIds=[] } = {}){
    const parsed = new DOMParser().parseFromString(svgText, 'image/svg+xml');
    if (parsed.querySelector('parsererror')) return null;
    const root = parsed.documentElement;
    const vb = (root.getAttribute('viewBox')||'').split(/\s+/).map(Number);
    const w = parseFloat(root.getAttribute('width')) || vb[2] || defaultW;
    const h = parseFloat(root.getAttribute('height')) || vb[3] || defaultH;
    this.resetIds();
    const children = [...root.children].filter(el=>!skipIds.includes(el.getAttribute('id'))).map(c=>this.parseElement(c));
    return { w, h, children };
  }

  escapeAttr(s){ return String(s).replace(/&/g,'&amp;').replace(/"/g,'&quot;').replace(/</g,'&lt;'); }
  escapeText(s){ return String(s).replace(/&/g,'&amp;').replace(/</g,'&lt;').replace(/>/g,'&gt;'); }

  // JSON node -> indented SVG text (recursive)
  serializeNode(node, depth=1){
    const pad = '  '.repeat(depth);
    const attrs = Object.entries(node.attrs||{}).map(([k,v])=>` ${k}="${this.escapeAttr(v)}"`).join('');
    const kids = (node.children||[]).map(c=>this.serializeNode(c, depth+1)).join('\n');
    const text = node.text!==undefined ? this.escapeText(node.text) : '';
    if (!kids && !text) return `${pad}<${node.type}${attrs}/>`;
    if (kids) return `${pad}<${node.type}${attrs}>\n${kids}\n${pad}</${node.type}>`;
    return `${pad}<${node.type}${attrs}>${text}</${node.type}>`;
  }

  serializeSvg(children, { width, height }){
    const body = children.map(n=>this.serializeNode(n,1)).join('\n');
    return `<svg xmlns="${this.svgNS}" width="${width}" height="${height}" viewBox="0 0 ${width} ${height}">\n${body}\n</svg>`;
  }
}