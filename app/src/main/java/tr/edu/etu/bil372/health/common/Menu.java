package tr.edu.etu.bil372.health.common;

import java.util.List;
import java.util.Map;

/**
 * Rol bazlı menüler (ara rapor Bölüm 8). Her modül sahibi kendi sayfasının
 * controller'ını burada yazan URL'ye bağlar. Henüz yazılmamış sayfalar
 * "yapım aşamasında" sayfasına düşer (templates/error/404.html).
 */
public final class Menu {

    public record Item(String title, String url, String description, String owner) {}

    private Menu() {}

    private static final Map<Role, List<Item>> MENUS = Map.of(
        Role.HASTA, List.of(
            new Item("Randevu Al", "/patient/appointments/new", "Poliklinik, kurum ve doktor seçerek boş slot arama", "Zeynep"),
            new Item("Randevularım", "/patient/appointments", "Randevuları listeleme ve iptal etme", "Zeynep"),
            new Item("Muayene Geçmişi", "/patient/visits", "Geçmiş muayeneler ve tanılar", "Delfin"),
            new Item("Reçetelerim", "/patient/prescriptions", "Reçeteler ve ilaç kalemleri", "Delfin"),
            new Item("Tahlil Sonuçlarım", "/patient/labs", "Sonuçlar ve referans aralıkları", "İpek"),
            new Item("Paylaşım İzinleri", "/patient/shares", "Doktora süreli izin verme / geri alma", "İpek")),
        Role.DOKTOR, List.of(
            new Item("Günlük Randevular", "/doctor/appointments", "Günün listesi, tamamlandı / gelmedi işaretleme", "Zeynep"),
            new Item("Muayene Kaydı", "/doctor/visits", "Muayene açma, şikâyet, not ve tanı girme", "Delfin"),
            new Item("Reçete Yaz", "/doctor/prescriptions/new", "Reçete oluşturma, ilaç kalemi ekleme", "Delfin"),
            new Item("Tahlil", "/doctor/labs", "Tahlil sonucu girme ve görüntüleme", "İpek"),
            new Item("Hasta Kayıtları", "/doctor/patients", "İzin verilen hastaların kayıtları", "İpek")),
        Role.ADMIN, List.of(
            new Item("Kurum ve Poliklinik Yönetimi", "/admin/institutions", "Kurum ve poliklinik ekleme, düzenleme, silme", "İpek"),
            new Item("Doktor Yönetimi", "/admin/doctors", "Doktor ekleme, kurum ve poliklinikle ilişkilendirme", "Zeynep"),
            new Item("Takvim Yönetimi", "/admin/schedules", "Doktorlar için randevu slotu oluşturma", "Zeynep"),
            new Item("Raporlar", "/admin/reports", "Analitik sorguların sonuçları", "İpek"))
    );

    public static List<Item> forRole(Role role) {
        return MENUS.getOrDefault(role, List.of());
    }

    /** URL'ye göre menü öğesi (yapım aşamasındaki sayfada sahibini göstermek için). */
    public static Item findByUrl(String url) {
        return MENUS.values().stream().flatMap(List::stream)
                .filter(i -> i.url().equals(url)).findFirst().orElse(null);
    }
}
