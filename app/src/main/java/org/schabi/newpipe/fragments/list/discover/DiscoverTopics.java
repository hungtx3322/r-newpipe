package org.schabi.newpipe.fragments.list.discover;

import java.util.List;

/** Built-in discovery topics, each with Vietnamese and international search queries. */
public final class DiscoverTopics {
    private DiscoverTopics() {
    }

    public static final class Topic {
        public final String id;
        public final String name;
        public final List<String> queriesVi;
        public final List<String> queriesEn;

        Topic(final String id, final String name,
              final List<String> queriesVi, final List<String> queriesEn) {
            this.id = id;
            this.name = name;
            this.queriesVi = queriesVi;
            this.queriesEn = queriesEn;
        }
    }

    private static Topic t(final String id, final String name,
                           final List<String> vi, final List<String> en) {
        return new Topic(id, name, vi, en);
    }

    public static final List<Topic> ALL = List.of(
            t("science", "Khoa học",
                    List.of("khoa học thú vị", "thí nghiệm khoa học", "giải thích khoa học"),
                    List.of("science explained", "fascinating science", "physics explained")),
            t("tech", "Công nghệ",
                    List.of("công nghệ mới", "đánh giá công nghệ", "công nghệ tương lai"),
                    List.of("new technology", "how it works engineering", "future technology")),
            t("space", "Vũ trụ",
                    List.of("khám phá vũ trụ", "thiên văn học"),
                    List.of("space documentary", "astronomy", "universe explained")),
            t("history", "Lịch sử",
                    List.of("lịch sử thế giới", "lịch sử việt nam", "bí ẩn lịch sử"),
                    List.of("history documentary", "ancient history", "history explained")),
            t("nature", "Thiên nhiên",
                    List.of("thế giới động vật", "thiên nhiên hoang dã"),
                    List.of("wildlife documentary", "nature documentary", "ocean life")),
            t("travel", "Du lịch",
                    List.of("du lịch khám phá", "du lịch nước ngoài", "phượt"),
                    List.of("travel vlog", "travel documentary", "walking tour")),
            t("food", "Ẩm thực",
                    List.of("ẩm thực đường phố", "món ngon dễ làm"),
                    List.of("street food", "cooking recipe", "food documentary")),
            t("business", "Kinh doanh",
                    List.of("kinh doanh khởi nghiệp", "kinh tế học", "câu chuyện thương hiệu"),
                    List.of("business case study", "economics explained", "startup story")),
            t("mind", "Tâm lý",
                    List.of("tâm lý học", "phát triển bản thân"),
                    List.of("psychology explained", "self improvement", "philosophy")),
            t("art", "Nghệ thuật",
                    List.of("nghệ thuật hội họa", "thiết kế sáng tạo"),
                    List.of("art process", "design inspiration", "animation")),
            t("architecture", "Kiến trúc",
                    List.of("kiến trúc nhà đẹp", "nhà nhỏ thông minh"),
                    List.of("architecture", "tiny house tour", "amazing buildings")),
            t("music", "Âm nhạc",
                    List.of("nhạc acoustic", "live session việt"),
                    List.of("live session", "world music", "music performance")),
            t("sport", "Thể thao",
                    List.of("thể thao highlights", "bóng đá highlights"),
                    List.of("sports highlights", "extreme sports", "amazing athletes")),
            t("health", "Sức khỏe",
                    List.of("sức khỏe dinh dưỡng", "tập luyện tại nhà"),
                    List.of("health science", "nutrition explained", "home workout")),
            t("diy", "Tự làm",
                    List.of("tự làm DIY", "mẹo sửa chữa"),
                    List.of("DIY project", "restoration", "woodworking")),
            t("vehicle", "Xe cộ",
                    List.of("đánh giá xe", "xe độc lạ"),
                    List.of("car review", "how engines work", "aviation")),
            t("film", "Phim ngắn",
                    List.of("phim ngắn việt nam", "phim hoạt hình ngắn"),
                    List.of("short film", "animated short film"))
    );
}
