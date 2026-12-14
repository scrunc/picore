import arcade.*;
import org.illustro.picore.dialog.*;
import java.util.*;
import java.io.ByteArrayInputStream;
import java.util.zip.ZipInputStream;

public final class Check {
    public static void main(String[] args) throws Exception {
        var pack = new PiGlyphPack("arcade_test");
        PortalHub.install(pack);
        PortalRoutes.install(pack);
        KitCases.install(pack);
        KitShowcase.install(pack);
        RewardMenu.install(pack);
        pack.seal();
        for (boolean motion : new boolean[]{false,true}) {
            var values=Map.of("balance","84 shards","state","kit_no","spawnTab","tab0","rtpTab","tab1");
            for (var canvas : List.of(
                    PortalHub.draw(pack,values,Map.of(),Map.of(),Map.of(),motion),
                    PortalRoutes.draw(pack,values,Map.of(),Map.of(),Map.of(),motion),
                    KitCases.draw(pack,values,Map.of(),Map.of(),Map.of(),motion),
                    KitShowcase.draw(pack,values,Map.of(),Map.of(),Map.of(),motion),
                    RewardMenu.draw(pack,values,Map.of(),Map.of(),Map.of(),motion))) {
                if (canvas.build().children().size()<5) throw new AssertionError("Empty screen");
            }
        }
        var bytes=pack.toZipBytes("Arcade test");
        int sprites=0;
        try(var zip=new ZipInputStream(new ByteArrayInputStream(bytes))) {
            for(var entry=zip.getNextEntry();entry!=null;entry=zip.getNextEntry())
                if(entry.getName().contains("/textures/dialog/")) sprites++;
        }
        if(sprites<50) throw new AssertionError("Missing sprites: "+sprites);
        System.out.println("5 screens x 2 motion states, "+sprites+" textures, "+bytes.length+" bytes");
    }
}
