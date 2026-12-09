package l2unpacker;
import acmi.l2.clientmod.io.UnrealPackage;
import java.io.File; import java.util.*; import java.util.regex.*;
public final class LocScan {
 public static void main(String[] a) throws Exception {
  double qx=Double.parseDouble(a[1]),qy=Double.parseDouble(a[2]),qz=Double.parseDouble(a[3]),r=Double.parseDouble(a[4]);
  String filter = a.length>5 ? a[5] : "Light|Emitter|Projector|Spotlight";
  Pattern locPat=Pattern.compile("X\\s*=\\s*([-+0-9.eE]+).*?Y\\s*=\\s*([-+0-9.eE]+).*?Z\\s*=\\s*([-+0-9.eE]+)",Pattern.DOTALL);
  try(UnrealPackage up=new UnrealPackage(new File(a[0]),true)){
   List<String[]> rows=new ArrayList<>();
   for(var e: up.getExportTable()){
    String cls; try{cls=e.getFullClassName();}catch(Exception ex){continue;}
    if(!cls.matches(".*("+filter+").*") || cls.matches(".*(Sprite|Mesh|Beam|VertMesh)Emitter.*")) continue;
    Map<String,String> p=EffectDecompiler.readTaggedProperties(up,e);
    String loc=p.get("Location"); if(loc==null) continue;
    Matcher m=locPat.matcher(loc); if(!m.find()) continue;
    float x=Float.parseFloat(m.group(1)),y=Float.parseFloat(m.group(2)),z=Float.parseFloat(m.group(3));
    double d=Math.sqrt((x-qx)*(x-qx)+(y-qy)*(y-qy)+(z-qz)*(z-qz));
    if(d>r) continue;
    rows.add(new String[]{String.format(Locale.US,"%.0f",d), e.getObjectName().getName(), cls,
      String.format(Locale.US,"%.0f %.0f %.0f",x,y,z),
      "bCorona="+p.getOrDefault("bCorona",""),
      "LightEffect="+p.getOrDefault("LightEffect",""),
      "LightRadius="+p.getOrDefault("LightRadius",""),
      "LightBrightness="+p.getOrDefault("LightBrightness",""),
      "Skin="+p.getOrDefault("Skin",""),
      "Tag="+p.getOrDefault("Tag","")});
   }
   rows.sort(Comparator.comparingDouble(s->Double.parseDouble(s[0])));
   rows.forEach(s->System.out.println(String.join("\t",s)));
   System.out.println("COUNT="+rows.size());
  }
 }
}