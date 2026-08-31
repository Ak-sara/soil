class svgEL {
  constructor(el){
    const node = document.createElementNS("http://www.w3.org/2000/svg", el);
    node.attr = (attr, value) => { node.setAttribute(attr, value); return node; };
    node.attrs = (obj={}) => { Object.entries(obj).forEach(([k,v])=>node.setAttribute(k,v)); return node; };
    node.text = (str) => { node.textContent = str; return node; };
    node.appendTo = (parent) => { if (parent) parent.appendChild(node); return node; };
    return node; // `new svgEL(...)` returns the real DOM node itself
  }
}
class El extends svgEL{ constructor(tag, attrs={}){ super(tag);
  this.attrs(attrs);
} }
class Path extends svgEL{ constructor(d='',id=''){ super('path');
    if (d) this.attr('d', d);
    if (id) this.attr('id', id);
} }
class Rect extends svgEL{ constructor(w,h,x=0,y=0,id=''){ super('rect');
  this.attr('x', x);
  this.attr('y', y);
  this.attr('width', w);
  this.attr('height', h);
  if (id) this.attr('id', id);
} }
class Line extends svgEL{ constructor(x1,y1,x2,y2,id=''){ super('line');
  this.attr('x1', x1);
  this.attr('y1', y1);
  this.attr('x2', x2);
  this.attr('y2', y2);
  if (id) this.attr('id', id);
} }
class Text extends svgEL{ constructor(x,y,content='',id=''){ super('text');
  this.attr('x', x);
  this.attr('y', y);
  if (content!=='') this.text(content);
  if (id) this.attr('id', id);
} }