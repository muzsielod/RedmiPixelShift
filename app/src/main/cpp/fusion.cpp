#include <jni.h>
#include <android/bitmap.h>
#include <algorithm>
#include <array>
#include <cmath>
#include <cstdint>
#include <vector>
namespace {
std::array<int,256> makeIn(){std::array<int,256>a{};for(int i=0;i<256;i++){double v=i/255.0;a[i]=(int)std::lround((v<=.04045?v/12.92:std::pow((v+.055)/1.055,2.4))*65535);}return a;}
std::array<int,65536> makeOut(){std::array<int,65536>a{};for(int i=0;i<65536;i++){double v=i/65535.0,s=v<=.0031308?v*12.92:1.055*std::pow(v,1/2.4)-.055;a[i]=std::clamp((int)std::lround(s*255),0,255);}return a;}
const auto IN=makeIn();const auto OUT=makeOut();
struct BM{JNIEnv*e;jobject b;void*p=nullptr;AndroidBitmapInfo i{};bool ok=false;BM(JNIEnv*x,jobject y):e(x),b(y){ok=AndroidBitmap_getInfo(e,b,&i)==0&&i.format==ANDROID_BITMAP_FORMAT_RGBA_8888&&AndroidBitmap_lockPixels(e,b,&p)==0;}~BM(){if(ok)AndroidBitmap_unlockPixels(e,b);}};
inline int cl(int v,int a,int b){return std::max(a,std::min(b,v));}
inline int ring(int h,int o,int c){int v=h+o;return v>=c?v-c:v;}
double warp(const jdouble*a,int w,int h,double x,double y){double gx=x/(w*.25)-1,gy=y/(h*.25)-1;int x0=(int)floor(gx),y0=(int)floor(gy);double tx=gx-x0,ty=gy-y0;if(x0<0)x0=0,tx=0;else if(x0>1)x0=1,tx=1;if(y0<0)y0=0,ty=0;else if(y0>1)y0=1,ty=1;double t=a[y0*3+x0]*(1-tx)+a[y0*3+x0+1]*tx,b=a[(y0+1)*3+x0]*(1-tx)+a[(y0+1)*3+x0+1]*tx;return t*(1-ty)+b*ty;}
int gray(const uint8_t*g,int w,int h,double x,double y){int x0=floor(x),y0=floor(y),x1=std::min(w-1,x0+1),y1=std::min(h-1,y0+1);double tx=x-x0,ty=y-y0,t=g[y0*w+x0]*(1-tx)+g[y0*w+x1]*tx,b=g[y1*w+x0]*(1-tx)+g[y1*w+x1]*tx;return (int)lround(t*(1-ty)+b*ty);}
}
extern "C" JNIEXPORT jint JNICALL Java_io_github_muzsielod_redmipixelshift_JpegSuperResolution_nativeAddSamples(JNIEnv*e,jclass,jobject ob,jbyteArray wa,jbyteArray ca,jobject mb,jbyteArray ra,jbyteArray ma,jdoubleArray xa,jdoubleArray ya,jint fw,jint fid){
 BM o(e,ob),m(e,mb);if(!o.ok||!m.ok||o.i.width!=m.i.width*2||o.i.height!=m.i.height*2)return -1;
 int w=m.i.width,h=m.i.height,ow=o.i.width,oh=o.i.height;if(o.i.stride<ow*4||m.i.stride<w*4)return -2;
 auto W=(jbyte*)e->GetPrimitiveArrayCritical(wa,nullptr);if(!W)return -3;auto C=(jbyte*)e->GetPrimitiveArrayCritical(ca,nullptr);if(!C){e->ReleasePrimitiveArrayCritical(wa,W,0);return -3;}auto R=(jbyte*)e->GetPrimitiveArrayCritical(ra,nullptr);if(!R){e->ReleasePrimitiveArrayCritical(ca,C,0);e->ReleasePrimitiveArrayCritical(wa,W,0);return -3;}auto G=(jbyte*)e->GetPrimitiveArrayCritical(ma,nullptr);if(!G){e->ReleasePrimitiveArrayCritical(ra,R,JNI_ABORT);e->ReleasePrimitiveArrayCritical(ca,C,0);e->ReleasePrimitiveArrayCritical(wa,W,0);return -3;}
 auto X=e->GetDoubleArrayElements(xa,nullptr);auto Y=e->GetDoubleArrayElements(ya,nullptr);if(!X||!Y){if(X)e->ReleaseDoubleArrayElements(xa,X,JNI_ABORT);if(Y)e->ReleaseDoubleArrayElements(ya,Y,JNI_ABORT);e->ReleasePrimitiveArrayCritical(ma,G,JNI_ABORT);e->ReleasePrimitiveArrayCritical(ra,R,JNI_ABORT);e->ReleasePrimitiveArrayCritical(ca,C,0);e->ReleasePrimitiveArrayCritical(wa,W,0);return -3;}
 double miny=*std::min_element(Y,Y+9),maxy=*std::max_element(Y,Y+9);int cap=std::max(6,(int)ceil(2*(maxy-miny))+6);
 std::vector<int> rr((size_t)cap*ow),gg((size_t)cap*ow),bb((size_t)cap*ow);auto*dst=(uint8_t*)o.p;auto*src=(uint8_t*)m.p;int first=-1,count=0,head=0,reject=0;
 auto load=[&](int y,int s){auto*p=dst+(size_t)y*o.i.stride;int b=y*ow;for(int x=0;x<ow;x++){int q=x*4,z=(uint8_t)W[b+x];rr[s*ow+x]=IN[p[q]]*z;gg[s*ow+x]=IN[p[q+1]]*z;bb[s*ow+x]=IN[p[q+2]]*z;}};
 auto flush=[&](int y,int s){auto*p=dst+(size_t)y*o.i.stride;int b=y*ow;for(int x=0;x<ow;x++){int z=(uint8_t)W[b+x];if(!z)continue;int inv=(int)(((1LL<<24)+z/2)/z);int r=(int)(((int64_t)rr[s*ow+x]*inv+(1LL<<23))>>24),g=(int)(((int64_t)gg[s*ow+x]*inv+(1LL<<23))>>24),bl=(int)(((int64_t)bb[s*ow+x]*inv+(1LL<<23))>>24);p[x*4]=OUT[cl(r,0,65535)];p[x*4+1]=OUT[cl(g,0,65535)];p[x*4+2]=OUT[cl(bl,0,65535)];p[x*4+3]=255;}};
 for(int y=0;y<h;y++){int mino=std::max(0,(int)floor(2*(y-maxy))-1),maxo=std::min(oh-1,(int)floor(2*(y-miny))+2);if(maxo<mino)continue;if(first<0)first=mino;int f=std::min(count,std::max(0,mino-first));for(int k=0;k<f;k++)flush(first+k,ring(head,k,cap));head=ring(head,f,cap);first+=f;count-=f;if(first<mino)first=mino,count=0;while(first+count<=maxo){if(count>=cap){reject=-4;goto done;}load(first+count,ring(head,count,cap));count++;}
 auto*row=src+(size_t)y*m.i.stride;for(int x=0;x<w;x++){double rx=x-warp(X,w,h,x,y),ry=y-warp(Y,w,h,x,y);if(rx<1||ry<1||rx>=w-2||ry>=h-2)continue;int rl=gray((uint8_t*)R,w,h,rx,ry),q=x*4,lum=(77*row[q]+150*row[q+1]+29*row[q+2])>>8;int ix=cl((int)lround(rx),1,w-2),iy=cl((int)lround(ry),1,h-2),ri=iy*w+ix;int gx=(uint8_t)R[ri+1]-(uint8_t)R[ri-1],gy=(uint8_t)R[ri+w]-(uint8_t)R[ri-w],gm=abs(gx)+abs(gy),th=28+std::min(28,gm*3/8);if(abs(lum-rl)>th){reject++;continue;}int sw=fw;if(gm>=24){int mi=cl(y,1,h-2)*w+cl(x,1,w-2),mx=(uint8_t)G[mi+1]-(uint8_t)G[mi-1],my=(uint8_t)G[mi+w]-(uint8_t)G[mi-w],mm=abs(mx-gx)+abs(my-gy),tol=32+gm*3/4;if(mm>tol*3){reject++;continue;}sw=std::max(3,(int)lround(fw*(1-.30*std::min(1.0,mm/(double)tol))));}
 int lr=IN[row[q]],lg=IN[row[q+1]],lb=IN[row[q+2]];double fx=2*rx,fy=2*ry;int x0=floor(fx),y0=floor(fy);double tx=fx-x0,ty=fy-y0;int xs[4]={x0,x0+1,x0,x0+1},ys[4]={y0,y0,y0+1,y0+1};double fs[4]={(1-tx)*(1-ty),tx*(1-ty),(1-tx)*ty,tx*ty};
 for(int j=0;j<4;j++){int xx=xs[j],yy=ys[j];if(fs[j]<=.0001||xx<0||xx>=ow||yy<first||yy>=oh||yy>=first+cap)continue;int add=(int)lround(fs[j]*sw);if(add<=0)continue;int idx=yy*ow+xx,cv=(uint8_t)C[idx],last=cv>>4,n=cv&15;if(last!=fid)C[idx]=(jbyte)((fid<<4)|std::min(15,n+1));int s=ring(head,yy-first,cap),p=s*ow+xx,z=(uint8_t)W[idx];if(z+add>255){rr[p]=(rr[p]+1)>>1;gg[p]=(gg[p]+1)>>1;bb[p]=(bb[p]+1)>>1;z=(z+1)>>1;}rr[p]+=lr*add;gg[p]+=lg*add;bb[p]+=lb*add;W[idx]=(jbyte)(z+add);}
 }}
 for(int k=0;k<count;k++)flush(first+k,ring(head,k,cap));
done:e->ReleaseDoubleArrayElements(ya,Y,JNI_ABORT);e->ReleaseDoubleArrayElements(xa,X,JNI_ABORT);e->ReleasePrimitiveArrayCritical(ma,G,JNI_ABORT);e->ReleasePrimitiveArrayCritical(ra,R,JNI_ABORT);e->ReleasePrimitiveArrayCritical(ca,C,0);e->ReleasePrimitiveArrayCritical(wa,W,0);return reject;
}