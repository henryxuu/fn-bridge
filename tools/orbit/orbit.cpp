// Near Orbit. Independent off-axis views in metres. Original stereo short for FN Bridge.
#include <cmath>
#include <cstdio>
#include <vector>
#include <algorithm>
#include <cstdint>
#include <cstdlib>
using namespace std;
constexpr int W=960,H=540; constexpr float F=645.f, focus=8.0f;
float sat(float x){return clamp(x,0.f,1.f);}
float sm(float x){x=sat(x);return x*x*(3-2*x);}
float ramp(float x,float a,float b){return sm((x-a)/(b-a));}
float sq(float x){return x*x;}
struct V{float r=0,g=0,b=0;
 V operator+(V a)const{return {r+a.r,g+a.g,b+a.b};}
 V operator*(float s)const{return {r*s,g*s,b*s};}
};
float hash2(int x,int y){uint32_t i=uint32_t(x)*19349663u+uint32_t(y)*83492791u;i^=i>>16;i*=0x7feb352d;i^=i>>15;i*=0x846ca68b;i^=i>>16;return (i&65535)/65535.f;}
float noise(float x,float y){
 int i=floor(x),j=floor(y);float a=sm(x-i),b=sm(y-j);
 return (hash2(i,j)*(1-a)+hash2(i+1,j)*a)*(1-b)+(hash2(i,j+1)*(1-a)+hash2(i+1,j+1)*a)*b;
}
float clouds(float x,float y){
 float a=0,b=.52;
 for(int k=0;k<7;k++){a+=noise(x,y)*b;b*=.50;float u=1.7*x-1.16*y+71;y=1.16*x+1.7*y;x=u;}return a;
}
// Eight original line symbols and a separator for the instrument display.
// Strokes use a 24-unit grid. No font, bitmap, subtitle track or library.
struct Wire {float x1,y1,x2,y2;};
constexpr Wire linework[][18] = {
 // 近
 {{2,2,5,5},{1,10,5,10},{5,10,5,18},{1,22,5,18},{5,18,10,21},{10,21,23,21},
  {9,5,20,2},{9,5,9,12},{9,12,7,17},{9,9,23,9},{17,9,17,18}},
 // 轨
 {{1,5,11,5},{7,1,2,12},{2,12,11,12},{7,9,7,23},{1,18,11,16},
  {12,7,20,7},{15,1,15,12},{15,12,14,17},{14,17,10,22},{20,7,19,21},{19,21,22,21},{22,21,23,18}},
 // 一
 {{1,12,23,12}},
 // 号
 {{5,2,19,2},{19,2,19,8},{19,8,5,8},{5,8,5,2},{1,12,23,12},{7,12,5,16},
  {5,16,19,16},{19,16,18,21},{18,21,17,22},{17,22,12,22}},
 // 准
 {{1,4,4,7},{1,21,5,13},{12,1,6,11},{9,7,9,23},{15,1,17,5},{10,6,23,6},
  {9,11,22,11},{9,16,22,16},{9,21,23,21},{16,6,16,21}},
 // 备
 {{9,1,3,7},{8,3,19,3},{19,3,15,7},{15,7,10,10},{10,10,1,13},
  {7,5,13,9},{13,9,23,12},{5,13,19,13},{19,13,19,23},{5,13,5,23},{5,22,19,22},
  {5,17.5f,19,17.5f},{12,13,12,21}},
 // 交
 {{10,1,13,4},{1,5,23,5},{8,8,2,13},{16,8,22,13},{7,12,12,18},{12,18,22,23},
  {17,12,12,18},{12,18,2,23}},
 // 会
 {{12,1,7,6},{7,6,1,10},{12,1,17,6},{17,6,23,10},{7,10,17,10},{2,14,22,14},
  {10,14,5,21},{5,21,19,20},{16,17,21,23}},
 // ，
 {{0,18,1,19},{1,19,-1,22}}
};
float lettering(float x,float y) {
 int k=8;
 if(x < -6)k=clamp(int((x+117)/28),0,3);
 if(x >  5)k=clamp(int((x-5)/28),0,3)+4;
 if(k<8)x-=k<4 ? -115+k*28 : 7+(k-4)*28;
 float d=12.f;
 for(const auto &w:linework[k]){
   float dx=w.x2-w.x1,dy=w.y2-w.y1,len=dx*dx+dy*dy;
   if(len==0)break;
   float h=sat(((x-w.x1)*dx+(y-w.y1)*dy)/len);
   d=min(d,sq(x-w.x1-h*dx)+sq(y-w.y1-h*dy));
 }
 float r=sqrt(d);
 return .85f*ramp(r,1.52f,.40f)+.15f*ramp(r,3.f,0.f);
}

struct Background{V base, morning; float radius;};
Background sky(float x,float y){
 float q=(y+0.35*x+92)/104;
 float neb=clouds((x+200)/194,(y+x*.25)/82);
 V c=V{2,6,14}+V{17,30,52}*(neb*neb*2/(1+q*q));
 for(int n:{12,37,89}){
  int i=floor(x/n),j=floor(y/n);float k=hash2(i+17*n,j); if(k<.52)continue;
  float dx=x-(i+.1+.8*hash2(i,j))*n,dy=y-(j+.1+.8*hash2(i,j+42))*n;
  float d=(dx*dx+dy*dy)/(n*.012f);
  c=c+(hash2(j,i+8)>.25?V{137,188,255}:V{245,208,157})*((.15f+k*k*k)*(.92f/(1+d*d)+.08f/(1+.05f*d)));
 }
 float rx=x+104,ry=y-780,R=764,dist=sqrt(rx*rx+ry*ry)-R;
 float rim=exp(-abs(dist)/4.2f),skyline=exp(-abs(dist)/28.f);
 float nx=rx/R,ny=ry/R,nz=sqrt(max(0.f,1-nx*nx-ny*ny));
 float u=atan2(nx,nz+.02f),v=acos(clamp(-ny,-1.f,1.f));
 float swirl=clouds(4*u,12*v);float cloud=clouds(24*u+4*swirl,74*v+8*swirl);
 float land=clouds(5*u-12,13*v+3*swirl);float city=(land>.48&&land<.57&&hash2(int(x),int(y))>.93)?55*noise(u*40,v*100):0;
 V dark=V{1,4,9}+V{14,36,74}*(cloud*cloud*exp(-abs(dist)/76.f))+V{1,.64,.28}*city;
 V day=V{32,54,75}+V{124,108,82}*ramp(cloud,.38,.81)+V{31,13,8}*land;
 float mask=ramp(dist, .65,-.65);
 V glow=V{51,119,186}*rim+V{12,53,104}*skyline;
 return {c*(1-mask)+dark*mask+glow,day*(mask*exp(-abs(dist)/110.f))+V{120,40,4}*(skyline+rim),dist};
}
// Parallel optical axes. The convergence plane is 8 m from the viewpoint.
struct Eye{
 float ex; vector<Background> bg; vector<V> pix;vector<float>depth;
 Eye(float eye):ex(eye),bg(W*H),pix(W*H),depth(W*H){
  for(int y=0;y<H;y++)for(int x=0;x<W;x++)bg[y*W+x]=sky(x-W/2-ex*F/focus,y-H/2);
 }
 // Ship is built from solids, projected with a common parallel camera pair.
 struct P{float x,y,z;};
 P project(float x,float y,float z){return {W*.5f+F*((x-ex)/z+ex/focus),H*.5f+F*y/z,z};}
 void triangle(P a,P b,P c,V color){
  float det=(b.y-c.y)*(a.x-c.x)+(c.x-b.x)*(a.y-c.y);if(abs(det)<.0001)return;
  for(int j=max(0,int(min({a.y,b.y,c.y})));j<=min(H-1,int(max({a.y,b.y,c.y})));j++)
   for(int i=max(0,int(min({a.x,b.x,c.x})));i<=min(W-1,int(max({a.x,b.x,c.x})));i++){
    float x=i+.5f-c.x,y=j+.5f-c.y,u=((b.y-c.y)*x+(c.x-b.x)*y)/det,v=((c.y-a.y)*x+(a.x-c.x)*y)/det;
    if(u<0||v<0||u+v>1)continue;
    float z=1/(u/a.z+v/b.z+(1-u-v)/c.z);
    int p=j*W+i;if(z<depth[p]){depth[p]=z;pix[p]=color;}
   }
 }
 // Ship-relative geometry, translated with a small pitch and roll.
 float cx,cy,cz,ca,sa,roll;
 P world(float x,float y,float z){
  float t=x*ca+z*sa;
  return project(cx+t-y*roll,cy+y+t*roll,cz+z*ca-x*sa);
 }
 void box(float x,float y,float z,float a,float b,float c,V color){
  P p[8];for(int i=0;i<8;i++)p[i]=world(x+a*((i&1)-.5f),y+b*(((i>>1)&1)-.5f),z+c*(((i>>2)&1)-.5f));
  auto face=[&](int s,int t,int u,int v,float k){triangle(p[s],p[t],p[u],color*k);triangle(p[s],p[u],p[v],color*k);};
  face(0,1,3,2,.73);face(5,4,6,7,.45);face(4,5,1,0,1.32);face(3,7,6,2,.28);face(1,5,7,3,1.35);face(4,0,2,6,.43);
 }
 void ship(float t){
  float k=t-12,run=max(-4.1f,k);
  cx=-1.65f*run+.04f*sin(t);
  cz=7.65f+.40f*sq(min(0.f,run))+4.0f*(1-ramp(t,4,9))+.1f*max(0.f,run);
  if(t>12)cx-=.13f*k*k;
  cy=-.89f-.06f*run+.1f*sin(t*.8);roll=.085f*sin(t*.6f)-.07f;
  ca=cos(-.43f+.08f*k);sa=sin(-.43f+.08f*k);
  V hull{148,162,174},iron{44,54,69},copper{197,111,45},window{95,213,251};
  box(.05,0,0,2.9,.46,.73,iron);box(-1.18,0,0,.69,.4,.58,hull);box(-1.39,-.1,0,.39,.2,.55,iron);
  box(-1.41,-.09,-.284,.25,.065,.015,window);box(-1.5,.04,-.28,.25,.04,.025,copper);
  for(int i=0;i<6;i++){
   float x=-.76+i*.31;box(x,0,0,.288,.57,.82,i==4?copper:hull);
   box(x,-.11,-.417,.22,.069,.021,iron);box(x,-.11,-.429,.14,.022,.006,window);
   box(x,.14,-.42,.24,.11,.018,i%2?iron:V{95,109,137});
  }
  box(.15,-.41,0,.38,.29,.37,iron);box(.15,-.67,0,.028,.37,.03,hull);box(.15,-.866,0,.049,.04,.04,V{255,105,54});
  for(int s:{-1,1}){
   box(.56,0,s*.75,.82,.14,.96,hull);
   for(int i=0;i<5;i++) box(.25+i*.18,0,s*1.09,.17,.42,.42,i==1?copper:iron);
   box(1.18,0,s*1.09,.26,.31,.34,hull);box(1.36,0,s*1.09,.21,.26,.29,V{255,164,50});
   box(-.25,s*.52,0,.13,.6,.18,hull);
   box(-.25,s*.86,0,1.22,.25,.11,iron);
   for(int i=0;i<10;i++)box(-.77+i*.115,s*.86,-.068,.105,.21,.025,V{55,105,149});
  }
  for(int s:{-1,1}){
   auto e=world(1.44,0,s*1.09);
   float scale=F/e.z/80.f;
   for(int j=max(0,int(e.y-135));j<min(H,int(e.y+135));j++)
    for(int i=max(0,int(e.x-135));i<min(W,int(e.x+280));i++){
     float u=(i-e.x)/scale,v=(j-e.y)/scale-u*roll;
     float glow=ramp(u*u+v*v,10800,3900)/(1+(u*u+v*v)*.0024f);
     float jet=u<0?0:ramp(u,225,166)*ramp(abs(v),60,40)*exp(-u*.024f)/(1+v*v*.026f);
     pix[j*W+i]=pix[j*W+i]+V{236,78,19}*(glow*.84f+jet*(.94f+.07f*sin(39*t)))+V{191,187,160}*(jet*jet);
    }
  }
 }
 void render(float t,unsigned char* buf){
  float rise=ramp(t,19.9,27.7),light=ramp(t,19.6,25.6),fade=ramp(t,0,1.25)*ramp(t,29.85,28.2);
  float sx=93+F*ex/focus,sy=78-103*rise,pass=ramp(t,6.8,10)*ramp(t,16.4,14.9);
  for(int j=0,p=0;j<H;j++)for(int i=0;i<W;i++,p++){
   float x=i-W*.5f-sx,y=j-H*.5f-sy,r2=x*x+y*y;
   auto q=bg[p];float scatter=light/(1+sq(x/220));
   float g=light*(1/(1+r2*.00011f)+2.6f/(1+r2*.0017f)+.6f/(1+sq(y*.25f)+sq(x*.006f)));
   float core=ramp(r2,600,485)*ramp(q.radius,-1,1)*rise;
   pix[p]=q.base+q.morning*scatter+V{249,124,42}*g+V{300,298,255}*core;
   depth[p]=1e5;
  }
  if(t<17.6)ship(t);
  float px=sat(.84f-(t-8)*.105f);
  for(int j=0,p=0;j<H;j++)for(int i=0;i<W;i++,p++){
   float x=(i-W*.5f-ex*F*(1/focus-1/2.82f)),y=j-H*.5f;
   float u=abs(x),v=abs(y+15),d=max({u-408,v-194,(u+v-522)*.707f});
   float g=pass/(1+sq((i-px*W)/146.f));
   V c=pix[p];float warm=light*(.3f+.7f/(1+sq((x-sx)/322)));
   if(d>0){
    float foil= d<3?.95:d<9?.15:d<11?.82:d<24?.39:d<28?.16:d<31?.52:.24;
    if(d>32)foil*=.74f+.22f*cos(.05*x+.01*y);
    if((d>8 && d<25 && (int(u+v)%96<2)) || (d>36&&(int(u)%97<3)))foil*=.22;
    c=(V{38,66,95}+V{164,74,26}*warm+V{198,83,27}*g)*foil;
    if(d>14 && d<17 && v>190 && u>172 && u<248)c=V{66,178,207};
    if(d>18 && d<22 && u>402 && v<53 && int(v)%14<9)c=V{232,142,63};
   }else c=c+V{62,38,21}*((g+warm)/(1+sq(d/32)));
   // Independent foreground navigation console, nearer than the sill.
   float a=abs(i-W*.5f-ex*F*(1/focus-1/2.14f)),b=j-(451.f+max(0.f,a-215)*.36f);
   if(b>=0){
    c=(V{17,32,47}+V{60,35,14}*warm+V{63,26,8}*g)*(b<3?1.9f:b<8?.5f:1);
    if(b>15&&b<74&&a<188){
     c=V{4,15,23};int r=int(a),h=int(b-15);
     if(r<104&&((h%12==0)||(r%20==0)))c=V{15,56,73};
     if(r<99&&abs(h-30-5*sin(r*.075f+t))<.95f)c=V{55,168,180};
     if(r>118&&r<169&&h>12&&h<42&&(r%8<=3)&&h>30+8*sin(t+r*.2f))c=V{49,166,187};
     if(r>173&&r<179&&h>9&&h<16)c=V{252,118,42};
     // The message lives on the same projected plane as the console.
     if(t>2.f && t<6.45f && r<118){
       float dx=(i+.5f-W*.5f-ex*F*(1/focus-1/2.14f));
       float display=ramp(t,2.08f,2.38f)*ramp(t,6.34f,5.86f);
       float lead=ramp(t,3.68f,3.88f);
       float opacity=dx<4?.97f:lead;
       V base{3,15,22}, ink=dx<4?V{92,228,243}:V{244,228,174};
       if(h>=45 && h<47)base=dx<226*sat((t-2.55f)/2.56f)-113?V{39,124,152}:V{11,43,56};
       float pen=lettering(dx,h+.5f-15);
       c=c*(1-display)+(base+ink*(pen*opacity))*display;
     }
    }
   }
   c=c*(fade*(1.f-.26f*(sq(x/W)+sq(y/H))));
   int offset=(j*2*W+i)*3;
   for(float h:{c.r,c.g,c.b})buf[offset++]=uint8_t(clamp(h,0.f,255.f));
  }
 }
};
// Emit 720 interleaved RGB24 stereo frames, or one optional frame number.
int main(int argc,char**argv){
 Eye l(-.032f),r(.032f);vector<unsigned char>buf(W*H*6);
 int from=argc>1?atoi(argv[1]):0,end=argc>1?from+1:720;
 for(int n=from;n<end;n++){
  l.render(n/24.f,buf.data());r.render(n/24.f,buf.data()+W*3);
  if(fwrite(buf.data(),1,buf.size(),stdout)!=buf.size())return 1;
 }
}
