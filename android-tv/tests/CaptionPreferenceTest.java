package cn.yingying.tv;

public final class CaptionPreferenceTest {
    private static int checks;
    private static void check(boolean ok,String why){
        if(!ok)throw new AssertionError(why);
        checks++;
    }
    private static int score(CaptionPreference p,String lang){
        return p.score(lang,lang,null,false,false,false);
    }
    public static void main(String[] args){
        CaptionPreference p=new CaptionPreference();
        p.episode("one.mkv");
        int generic=score(p,"zh"),simple=score(p,"zh_Hans"),trad=score(p,"zh-Hant");
        check(simple>generic&&generic>trad&&trad>0,"script ranking");
        check(score(p,"zh-CN")==simple&&score(p,"zh-HK")==trad,"regions");
        check(score(p,"chi")==generic&&score(p,"zho")==generic&&score(p,"cmn")==generic,"aliases");
        check(score(p,"en")==0&&score(p,"und")==0&&score(p,null)==0,"preserve non-Chinese defaults");
        check(p.score("a",null,"简中",false,false,false)==simple,"label only");
        check(p.score("a","und","Traditional Chinese",false,false,false)==trad,"English label");
        check(p.score("a","en","Traditional",false,false,false)==0,"unrelated label");
        check(p.score("a","zh-CN",null,true,false,true)<trad,"full captions before forced");
        check(p.score("a","zh-CN",null,false,true,true)<trad,"dialogue before commentary");
        check(p.score("a","zh",null,false,false,true)>generic,"default tie breaker");
        p.remember("en");
        p.episode("one.mkv");
        check(score(p,"en")>simple&&score(p,"zh")==0,"reopen keeps manual choice");
        check(p.score("second","en",null,false,false,false)==0,"same language, different track");
        p.remember(null);
        p.episode("one.mkv");
        check(p.off()&&score(p,"zh-CN")==0,"off survives reopen");
        p.remember("zh-Hant");
        check(!p.off()&&score(p,"zh-Hant")>simple&&score(p,"zh-CN")==0,"manual after off");
        p.episode("two.mkv");
        check(!p.off()&&score(p,"zh-CN")==simple,"new episode resets manual choice");
        p.remember(null);
        p.episode("three.mkv");
        check(!p.off()&&score(p,"zh-CN")==simple,"new episode resets off");
        System.out.println("PASS "+checks+" caption preference checks");
    }
}
